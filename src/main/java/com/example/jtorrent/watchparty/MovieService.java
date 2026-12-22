package com.example.jtorrent.watchparty;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * One video file shared with a room, to be played in the host's browser and sent from there to the others through the
 * call server. The browser may not be able to play the file (a Matroska container, HEVC, AC-3 sound); then FFmpeg makes
 * a stream it can play. Each shared movie has a link that only works for a while and only while it is shared.
 */
public final class MovieService implements AutoCloseable {

  /** How long a link works. */
  public static final long LINK_MILLIS = 12L * 60 * 60 * 1000;

  private static final Set<String> VIDEO = Set.of("mp4", "m4v", "webm", "mkv", "avi", "mov", "ogv", "ts", "mpg", "mpeg",
      "wmv", "flv", "3gp");
  private static final SecureRandom RANDOM = new SecureRandom();

  private static final long MAX_SUBTITLE_BYTES = 2L * 1024 * 1024;

  /**
   * A shared movie.
   *
   * @param roomId the room
   * @param token what the link carries
   * @param file the video
   * @param name the file's name
   * @param expiresAt when the link stops working (milliseconds since 1970)
   */
  public record Shared(String roomId, String token, Path file, String name, long expiresAt) {
  }

  private final Supplier<List<Path>> allowedRoots;
  private final Supplier<List<String>> ffmpegCommand;
  private final LongSupplier clock;
  private final List<List<String>> encoders;
  /** The encoder that last produced output; tried first next time, so a machine with no graphics card does not retry NVENC for every movie. */
  private final AtomicReference<List<String>> workingEncoder = new AtomicReference<>();
  private final Map<String, Shared> byToken = new ConcurrentHashMap<>();
  private final Map<String, String> tokenOfRoom = new ConcurrentHashMap<>();
  private final Map<String, String> subtitleOf = new ConcurrentHashMap<>();
  private final Set<Process> running = ConcurrentHashMap.newKeySet();
  private final AtomicReference<String> lastError = new AtomicReference<>("");

  /**
   * Create the service.
   *
   * @param allowedRoots the folders a shared video may be in (downloads and shared folders)
   * @param ffmpegCommand the command that starts FFmpeg (the program and anything before the arguments), or null when
   *     FFmpeg is not available; asked each time so a change of settings counts
   */
  public MovieService(Supplier<List<Path>> allowedRoots, Supplier<List<String>> ffmpegCommand) {
    this(allowedRoots, ffmpegCommand, System::currentTimeMillis);
  }

  /**
   * Create the service with its own clock (for tests).
   *
   * @param allowedRoots the folders a shared video may be in
   * @param ffmpegCommand the command that starts FFmpeg, or null when there is none
   * @param clock the time in milliseconds since 1970
   */
  public MovieService(Supplier<List<Path>> allowedRoots, Supplier<List<String>> ffmpegCommand, LongSupplier clock) {
    this(allowedRoots, ffmpegCommand, clock, FfmpegEncoders.forSystem(System.getProperty("os.name", "")));
  }

  /**
   * Create the service with its own clock and its own list of encoders (for tests).
   *
   * @param allowedRoots the folders a shared video may be in
   * @param ffmpegCommand the command that starts FFmpeg, or null when there is none
   * @param clock the time in milliseconds since 1970
   * @param encoders the video encoders to try, best first (the arguments that choose each)
   */
  public MovieService(Supplier<List<Path>> allowedRoots, Supplier<List<String>> ffmpegCommand, LongSupplier clock,
      List<List<String>> encoders) {
    this.allowedRoots = allowedRoots;
    this.ffmpegCommand = ffmpegCommand;
    this.clock = clock;
    this.encoders = List.copyOf(encoders);
  }

  /**
   * Share a video with a room, replacing what it shared before.
   *
   * @param roomId the room
   * @param path the video's path
   * @return the shared movie
   * @throws IllegalArgumentException if the path is empty, is not a video file, or is outside the downloads and shared
   *     folders
   */
  public Shared share(String roomId, String path) {
    if (path == null || path.isBlank()) {
      throw new IllegalArgumentException("Give the path of a video file");
    }
    Path real = insideAllowedFolders(path);
    String name = real.getFileName().toString();
    String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
    if (!VIDEO.contains(extension)) {
      throw new IllegalArgumentException("\"" + name + "\" is not a video file");
    }
    byte[] random = new byte[18];
    RANDOM.nextBytes(random);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    Shared shared = new Shared(roomId, token, real, name, clock.getAsLong() + LINK_MILLIS);
    String old = tokenOfRoom.put(roomId, token);
    if (old != null) {
      byToken.remove(old);
      subtitleOf.remove(old);
    }
    byToken.put(token, shared);
    return shared;
  }

  /** A video that can be shared. */
  public record Video(Path file, String folder, long size) {
  }

  private static final int MAX_VIDEOS = 500;
  private static final int MAX_VISITED = 50_000;
  private static final int MAX_DEPTH = 8;

  /**
   * The videos in the folders a shared video may be in, newest first. Links to elsewhere are not followed, and a very big
   * folder is only looked through in part.
   *
   * @return at most {@value #MAX_VIDEOS}
   */
  public List<Video> videos() {
    Map<Path, Video> found = new java.util.LinkedHashMap<>();
    Map<Path, Long> changed = new java.util.HashMap<>();
    int[] visited = {0};
    for (Path given : allowedRoots.get()) {
      Path root;
      try {
        root = given.toRealPath();
        Files.walkFileTree(root, Set.of(), MAX_DEPTH, new java.nio.file.SimpleFileVisitor<>() {
          @Override
          public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes about) {
            if (++visited[0] > MAX_VISITED) {
              return java.nio.file.FileVisitResult.TERMINATE;
            }
            String name = file.getFileName().toString();
            int dot = name.lastIndexOf('.');
            if (about.isRegularFile() && dot > 0 && VIDEO.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT))) {
              Path within = root.relativize(file).getParent();
              Path base = root.getFileName() == null ? root : root.getFileName();
              found.put(file, new Video(file, within == null ? base.toString() : base.resolve(within).toString(),
                  about.size()));
              changed.put(file, about.lastModifiedTime().toMillis());
            }
            return java.nio.file.FileVisitResult.CONTINUE;
          }

          @Override
          public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException e) {
            return java.nio.file.FileVisitResult.CONTINUE; // a folder that may not be read holds nothing to offer
          }
        });
      } catch (IOException e) {
        continue; // a folder that is not there holds nothing
      }
    }
    return found.values().stream()
        .sorted(java.util.Comparator.comparing((Video video) -> changed.get(video.file())).reversed())
        .limit(MAX_VIDEOS).toList();
  }

  /** The real path of a file that exists and lies inside the download or a shared folder. */
  private Path insideAllowedFolders(String path) {
    Path real;
    try {
      Path given = Path.of(path.trim());
      if (!Files.isRegularFile(given)) {
        throw new IllegalArgumentException("\"" + path.trim() + "\" is not a file");
      }
      real = given.toRealPath();
    } catch (java.nio.file.InvalidPathException | IOException e) {
      throw new IllegalArgumentException("\"" + path.trim() + "\" is not a file", e);
    }
    boolean allowed = false;
    for (Path root : allowedRoots.get()) {
      try {
        if (real.startsWith(root.toRealPath())) {
          allowed = true;
          break;
        }
      } catch (IOException e) {
        continue; // a folder that is not there holds nothing
      }
    }
    if (!allowed) {
      throw new IllegalArgumentException("Only videos inside your downloads or shared folders can be shared");
    }
    return real;
  }

  /**
   * Choose the subtitles for the movie shared in a room (replacing any chosen before).
   *
   * @param roomId the room
   * @param path a {@code .srt} or {@code .vtt} file inside the downloads or shared folders, up to 2 MB
   * @return the subtitles as WebVTT
   * @throws IllegalArgumentException if no movie is shared in the room, or the file is not acceptable
   */
  public String shareSubtitles(String roomId, String path) {
    Shared shared = byRoom(roomId).orElseThrow(() -> new IllegalArgumentException("Share a movie first"));
    if (path == null || path.isBlank()) {
      throw new IllegalArgumentException("Give the path of a subtitle file");
    }
    Path real = insideAllowedFolders(path);
    String lower = real.getFileName().toString().toLowerCase(Locale.ROOT);
    if (!lower.endsWith(".srt") && !lower.endsWith(".vtt")) {
      throw new IllegalArgumentException("Subtitles must be a .srt or .vtt file");
    }
    try {
      if (Files.size(real) > MAX_SUBTITLE_BYTES) {
        throw new IllegalArgumentException("That subtitle file is too big (2 MB at most)");
      }
      String vtt = SubtitleConverter.toVtt(Files.readAllBytes(real));
      subtitleOf.put(shared.token(), vtt);
      return vtt;
    } catch (IOException e) {
      throw new IllegalArgumentException("The subtitle file could not be read", e);
    }
  }

  /**
   * The subtitles chosen for a movie link.
   *
   * @param token the movie link
   * @return WebVTT, empty when none were chosen or the link is not valid
   */
  public Optional<String> subtitles(String token) {
    return byToken(token).map(shared -> subtitleOf.get(shared.token()));
  }

  /**
   * Stop sharing in a room.
   *
   * @param roomId the room
   */
  public void stop(String roomId) {
    String token = tokenOfRoom.remove(roomId);
    if (token != null) {
      byToken.remove(token);
      subtitleOf.remove(token);
    }
  }

  /**
   * The movie a link belongs to.
   *
   * @param token what the link carries
   * @return the movie, empty when the link is unknown, ended or expired
   */
  public Optional<Shared> byToken(String token) {
    Shared shared = token == null ? null : byToken.get(token);
    if (shared == null) {
      return Optional.empty();
    }
    if (clock.getAsLong() > shared.expiresAt()) {
      stop(shared.roomId());
      return Optional.empty();
    }
    return Optional.of(shared);
  }

  /**
   * The movie a room shares.
   *
   * @param roomId the room
   * @return the movie, empty when it shares none
   */
  public Optional<Shared> byRoom(String roomId) {
    String token = tokenOfRoom.get(roomId);
    return token == null ? Optional.empty() : byToken(token);
  }

  /**
   * Whether FFmpeg can be started.
   *
   * @return true when a command for it is known
   */
  public boolean canTranscode() {
    return ffmpegCommand.get() != null;
  }

  /**
   * Start FFmpeg on a movie and give back what it makes: an MP4 in pieces, with H.264 video (at most 1080 lines) and AAC
   * sound, which any browser plays while it is still being made. Closing the stream stops FFmpeg.
   *
   * @param shared the movie
   * @param startSeconds where in the movie to begin
   * @return the stream
   * @throws IOException if FFmpeg is not available or cannot be started
   */
  public InputStream transcode(Shared shared, double startSeconds) throws IOException {
    List<String> base = ffmpegCommand.get();
    if (base == null) {
      throw new IOException("FFmpeg is not installed, so this video cannot be made playable in the browser. Install "
          + "FFmpeg or put ffmpeg next to the program, or choose an MP4 or WebM file.");
    }
    List<List<String>> order = new ArrayList<>(encoders);
    List<String> known = workingEncoder.get();
    if (known != null && order.remove(known)) {
      order.add(0, known);
    }
    for (List<String> encoder : order) {
      PushbackInputStream attempt = start(base, shared, startSeconds, encoder);
      int first = attempt.read();
      if (first >= 0) {
        attempt.unread(first);
        workingEncoder.set(encoder);
        return attempt;
      }
      attempt.close(); // it ended with nothing: this encoder does not work here (no such encoder, no graphics card); try the next
    }
    return InputStream.nullInputStream();
  }

  private PushbackInputStream start(List<String> base, Shared shared, double startSeconds, List<String> encoder)
      throws IOException {
    List<String> command = new ArrayList<>(base);
    command.addAll(List.of("-hide_banner", "-loglevel", "error", "-nostdin", "-ss",
        String.valueOf(Math.max(0, startSeconds)), "-i", shared.file().toString(), "-map", "0:v:0", "-map", "0:a:0?",
        "-vf", "scale=-2:'min(1080,ih)'"));
    command.addAll(encoder);
    command.addAll(List.of("-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "160k", "-ac", "2", "-f", "mp4", "-movflags",
        "frag_keyframe+empty_moov+default_base_moof", "pipe:1"));
    Process process = new ProcessBuilder(command).redirectInput(ProcessBuilder.Redirect.from(nullFile())).start();
    running.add(process);
    Thread.ofVirtual().name("ffmpeg-stderr").start(() -> {
      try {
        String said = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        if (!said.isEmpty()) {
          lastError.set(said);
        }
      } catch (IOException e) {
        lastError.set("could not read what FFmpeg said: " + e.getMessage());
      }
    });
    Thread.ofVirtual().name("ffmpeg-wait").start(() -> {
      try {
        process.waitFor();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        running.remove(process);
      }
    });
    return new PushbackInputStream(new FilterInputStream(process.getInputStream()) {
      @Override
      public void close() throws IOException {
        process.destroy();
        super.close();
      }
    }, 1);
  }

  private static java.io.File nullFile() {
    return new java.io.File(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? "NUL" : "/dev/null");
  }

  /**
   * How many FFmpeg processes run now.
   *
   * @return the number
   */
  public int runningProcesses() {
    return running.size();
  }

  /**
   * What the last FFmpeg said on its error output, for the message shown when a movie does not play.
   *
   * @return the text, empty when it said nothing
   */
  public String lastFfmpegError() {
    return lastError.get();
  }

  @Override
  public void close() {
    for (Process process : running) {
      process.destroy();
    }
    byToken.clear();
    tokenOfRoom.clear();
    subtitleOf.clear();
  }
}
