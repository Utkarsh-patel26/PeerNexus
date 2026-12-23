package com.example.jtorrent.player;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.streaming.StreamingManager;
import com.example.jtorrent.streaming.StreamingManager.StreamingSession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The one player of the application: it plays a file of a download (or a file on disk) and offers what the window, the
 * command line and the REST API need to drive and watch it. One file plays at a time; playing another stops the first.
 */
public final class PlayerService implements AutoCloseable {

  /** Gives the stream server, starting it if needed. */
  @FunctionalInterface
  public interface Streams {
    /**
     * The stream server.
     *
     * @return the manager
     * @throws Exception if it cannot start
     */
    StreamingManager get() throws Exception;
  }

  /** Creates the player for a file. */
  @FunctionalInterface
  public interface Backends {
    /**
     * Create a player.
     *
     * @param fileName the file to play
     * @param windowId the native window to draw in, or 0
     * @return the player and a note for the user
     * @throws PlayerException if there is no player for the file
     */
    PlayerFactory.Created create(String fileName, long windowId) throws PlayerException;
  }

  private final Streams streams;
  private final Function<String, TorrentSession> sessions;
  private final Backends backends;

  /** A film on its way to the screen: it can be given up at any moment, by Stop, another film or a removed download. */
  private static final class Opening {
    private String name = "";
    private String hash = "";
    private int file = -1;
    private StreamingSession stream;
    private java.util.concurrent.CompletableFuture<Void> reads;
    private PlaybackSession session;
  }

  private PlaybackSession current;
  private Opening opening;
  private String currentName = "";
  private String currentHash = "";
  private int currentFile = -1;
  private String note = "";
  private volatile String error = "";

  /**
   * Create the service.
   *
   * @param streams gives the stream server
   * @param sessions finds a running download by its info hash
   * @param backends creates players
   */
  public PlayerService(Streams streams, Function<String, TorrentSession> sessions, Backends backends) {
    this.streams = streams;
    this.sessions = sessions;
    this.backends = backends;
  }

  /**
   * The service with the real players.
   *
   * @param streams gives the stream server
   * @param sessions finds a running download by its info hash
   * @return the service
   */
  public static PlayerService standard(Streams streams, Function<String, TorrentSession> sessions) {
    return new PlayerService(streams, sessions, PlayerFactory::create);
  }

  /** Check known files before dispatch. Unknown downloads retain the asynchronous loading/error contract. */
  public void checkSelection(String hash, int index) throws PlayerException {
    TorrentSession session = sessions.apply(hash.toLowerCase(java.util.Locale.ROOT));
    if (session != null) {
      checkSelection(session, index);
    }
  }

  private static TorrentFile checkSelection(TorrentSession session, int index) throws PlayerException {
    TorrentFile torrent = session.getTorrentFile();
    if (torrent == null) {
      throw new PlayerException("The download's metadata is not loaded yet");
    }
    if (index < 0 || index >= Math.max(1, torrent.files().size())) {
      throw new PlayerException("No such file in the download");
    }
    if (session.isAwaitingFileSelection()) {
      throw new PlayerException("Finish choosing files before playing");
    }
    if (session.getFilePriority(index) == com.example.jtorrent.storage.FilePriority.SKIP) {
      throw new PlayerException("This file is skipped. Include it in Files before playing.");
    }
    // Encrypted file names are available only after opening the private manifest.
    if (session.shareKey() == null) {
      if ((torrent.files().isEmpty() ? torrent.totalLength() : torrent.files().get(index).length()) == 0) {
        throw new PlayerException("The selected file is empty");
      }
      String path = torrent.files().isEmpty() ? torrent.name() : torrent.files().get(index).path();
      if (!PlayableFiles.isPlayable(path)) {
        throw new PlayerException(path + " is not a video or audio file");
      }
    } else if (index == 0 || session.getFilePriority(0) == com.example.jtorrent.storage.FilePriority.SKIP) {
      throw new PlayerException("A private file needs its included manifest");
    }
    return torrent;
  }

  /**
   * Play a file of a download. Returns when the file is open and playing; the first pieces are fetched first, so this
   * may take a while on a slow download.
   *
   * @param hash the download's info hash
   * @param fileIndex the file's index in the torrent
   * @param windowId the native window to draw in, or 0 for a window of the player's own
   * @return the new session
   * @throws PlayerException if the file cannot be played; the message says why and what to do
   */
  public PlaybackSession play(String hash, int fileIndex, long windowId) throws PlayerException {
    Opening mine = prepareToPlay("", hash.toLowerCase(java.util.Locale.ROOT), fileIndex);
    TorrentSession session = sessions.apply(hash.toLowerCase(java.util.Locale.ROOT));
    if (session == null) {
      throw refused(mine, "No download with this hash");
    }
    try {
      TorrentFile torrent = checkSelection(session, fileIndex);
      StreamingManager streaming = streams.get();
      StreamingSession stream = streaming.startStreaming(session, fileIndex);
      reading(mine, stream);
      String name = stream.getFileName();
      if (name == null) {
        throw new PlayerException("The file's name is not known yet");
      }
      if (!PlayableFiles.isPlayable(name)) {
        throw new PlayerException(name + " is not a video or audio file");
      }
      String hashHex = torrent.infoHashHex();
      List<PlaybackSession.SubtitleSource> subtitles = new ArrayList<>();
      List<String> siblings = stream.siblingPaths();
      int own = session.shareKey() != null ? fileIndex - 1 : fileIndex; // a share's files are numbered from 1
      if (own >= 0 && own < siblings.size()) {
        for (SubtitleFinder.Offer offer : SubtitleFinder.find(siblings, own)) {
          int number = stream.siblingStreamIndex(offer.fileIndex());
          if (session.getFilePriority(number) == com.example.jtorrent.storage.FilePriority.SKIP) {
            continue;
          }
          streaming.startStreaming(session, number);
          subtitles.add(new PlaybackSession.SubtitleSource(offer.title(),
              "http://127.0.0.1:" + streaming.getPort() + "/stream/" + hashHex + "/" + number));
        }
      }
      String url = "http://127.0.0.1:" + streaming.getPort() + "/stream/" + hashHex + "/" + fileIndex;
      return begin(mine, stream, url, name, subtitles, windowId);
    } catch (PlayerException e) {
      fail(mine, e.getMessage());
      throw e;
    } catch (Exception e) {
      String reason = e.getMessage() == null ? e.toString() : e.getMessage();
      fail(mine, reason);
      throw new PlayerException(reason, e);
    } finally {
      finished(mine);
    }
  }

  /**
   * Play a file on this computer.
   *
   * @param file the file
   * @param windowId the native window to draw in, or 0
   * @return the new session
   * @throws PlayerException if it cannot be played
   */
  public PlaybackSession playFile(Path file, long windowId) throws PlayerException {
    Opening mine = prepareToPlay(String.valueOf(file.getFileName()), "", -1);
    if (!Files.isRegularFile(file)) {
      throw refused(mine, "There is no file " + file);
    }
    String name = file.getFileName().toString();
    if (!PlayableFiles.isPlayable(name)) {
      throw refused(mine, name + " is not a video or audio file");
    }
    try {
      List<PlaybackSession.SubtitleSource> subtitles = new ArrayList<>();
      try (var neighbours = Files.list(file.toAbsolutePath().getParent())) {
        List<Path> all = neighbours.sorted().toList();
        List<String> names = all.stream().map(p -> p.getFileName().toString()).toList();
        int index = names.indexOf(name);
        for (SubtitleFinder.Offer offer : SubtitleFinder.find(names, index)) {
          subtitles.add(new PlaybackSession.SubtitleSource(offer.title(),
              all.get(offer.fileIndex()).toAbsolutePath().toString()));
        }
      }
      return begin(mine, null, file.toAbsolutePath().toUri().toString(), name, subtitles, windowId);
    } catch (PlayerException e) {
      fail(mine, e.getMessage());
      throw e;
    } catch (Exception e) {
      String reason = e.getMessage() == null ? e.toString() : e.getMessage();
      fail(mine, reason);
      throw new PlayerException(reason, e);
    }
  }

  /** A refusal the state shows too, so that a caller who did not wait for the answer can still read why. */
  private PlayerException refused(Opening mine, String message) {
    fail(mine, message);
    return new PlayerException(message);
  }

  private Opening prepareToPlay(String name, String hash, int file) {
    Opening mine = new Opening();
    mine.name = name;
    mine.hash = hash;
    mine.file = file;
    Runnable before;
    synchronized (this) {
      before = takeAll();
      error = "";
      opening = mine;
    }
    before.run();
    return mine;
  }

  /** Leave the service idle, and return what closes the player that was there. Closing may take a second. */
  private synchronized Runnable takeAll() {
    PlaybackSession playing = current;
    Opening given = opening;
    current = null;
    opening = null;
    return () -> {
      if (playing != null) {
        playing.close();
      }
      if (given != null) {
        if (given.stream != null) {
          given.stream.abandonOpening(given.reads);
        }
        if (given.session != null) {
          given.session.close();
        }
      }
    };
  }

  private synchronized void reading(Opening mine, StreamingSession stream) throws PlayerException {
    requireWanted(mine);
    mine.stream = stream;
    mine.reads = stream.beginOpening();
  }

  private void requireWanted(Opening mine) throws PlayerException {
    if (opening != mine) {
      throw new PlayerException("The player was stopped before the file was open");
    }
  }

  /** Opens the file without holding the lock: the data may take minutes, and Stop and the state must not wait for it. */
  private PlaybackSession begin(Opening mine, StreamingSession stream, String url, String name,
      List<PlaybackSession.SubtitleSource> subtitles, long windowId) throws Exception {
    synchronized (this) {
      requireWanted(mine);
      mine.name = name;
    }
    PlayerFactory.Created created = backends.create(name, windowId);
    PlaybackSession session = new PlaybackSession(stream, created.backend(), url, name, subtitles);
    try {
      synchronized (this) {
        requireWanted(mine);
        mine.session = session;
      }
      session.start();
      finished(mine);
      session.play();
      synchronized (this) {
        requireWanted(mine);
        opening = null;
        current = session;
        currentName = name;
        currentHash = mine.hash;
        currentFile = mine.file;
        note = created.note();
      }
    } catch (Exception e) {
      session.close();
      throw e;
    }
    return session;
  }

  /** Remember why a file did not open, unless it is not the one that is wanted any more. */
  private synchronized void fail(Opening mine, String message) {
    if (opening != mine) {
      return;
    }
    opening = null;
    error = message == null ? "" : message;
    if (mine.stream != null) {
      mine.stream.abandonOpening(mine.reads);
    }
  }

  /**
   * The session that is playing.
   *
   * @return the session, or null
   */
  public synchronized PlaybackSession current() {
    return current;
  }

  private PlaybackSession required() throws PlayerException {
    PlaybackSession session = current();
    if (session == null) {
      throw new PlayerException("Nothing is playing");
    }
    return session;
  }

  /**
   * Go on playing.
   *
   * @throws PlayerException if nothing is playing
   */
  public void resume() throws PlayerException {
    required().play();
  }

  /**
   * Pause.
   *
   * @throws PlayerException if nothing is playing
   */
  public void pause() throws PlayerException {
    required().pause();
  }

  /**
   * Go to a time.
   *
   * @param positionMillis the time
   * @param playAfter whether to start playing from there once the data is in
   * @throws PlayerException if nothing is playing
   */
  public void seek(long positionMillis, boolean playAfter) throws PlayerException {
    if (playAfter) {
      required().seekAndPlay(positionMillis);
    } else {
      required().seek(positionMillis);
    }
  }

  /**
   * Change the speed.
   *
   * @param speed 1.0 is normal
   * @throws PlayerException if nothing is playing or the speed is out of range
   */
  public void setSpeed(double speed) throws PlayerException {
    required().backend().setSpeed(speed);
  }

  /**
   * Change the volume.
   *
   * @param percent 0 to 130
   * @throws PlayerException if nothing is playing or the volume is out of range
   */
  public void setVolume(int percent) throws PlayerException {
    required().backend().setVolume(percent);
  }

  /**
   * Turn the sound off or on.
   *
   * @param muted true for silence
   * @throws PlayerException if nothing is playing
   */
  public void setMuted(boolean muted) throws PlayerException {
    required().backend().setMuted(muted);
  }

  /**
   * Use an audio track.
   *
   * @param id the track's number
   * @throws PlayerException if nothing is playing or there is no such track
   */
  public void selectAudio(int id) throws PlayerException {
    required().backend().selectAudio(id);
  }

  /**
   * Use a subtitle track, or none.
   *
   * @param id the track's number, or -1 for none
   * @throws PlayerException if nothing is playing or there is no such track
   */
  public void selectSubtitle(int id) throws PlayerException {
    required().backend().selectSubtitle(id);
  }

  /**
   * Add a subtitle file from this computer and show it.
   *
   * @param file the file
   * @throws PlayerException if nothing is playing or the file cannot be added
   */
  public void addSubtitle(Path file) throws PlayerException {
    required().backend().addSubtitle(file);
  }

  /** Stop playing, or give up what is still opening, and close the player. */
  public void stop() {
    takeAll().run();
  }

  /**
   * A download is gone: stop its player and its streams.
   *
   * @param hash the download's info hash
   */
  public void removed(String hash) {
    Runnable close = () -> { };
    synchronized (this) {
      if (current != null && hash.equalsIgnoreCase(currentHash) || opening != null && hash.equalsIgnoreCase(opening.hash)) {
        close = takeAll();
      }
    }
    close.run();
  }

  /**
   * What the player is doing, as the REST API and the window show it.
   *
   * @return a map that serializes to JSON
   */
  public Map<String, Object> snapshot() {
    PlaybackSession session;
    Map<String, Object> result = new LinkedHashMap<>();
    synchronized (this) {
      session = current;
      if (session == null) {
        result.put("state", opening != null ? "loading" : "idle");
        if (opening != null) {
          result.put("file", opening.name);
          result.put("hash", opening.hash);
          result.put("fileIndex", opening.file);
        }
      }
    }
    if (session == null) {
      result.put("error", error);
      return result;
    }
    PlaybackSession.Status status = session.status();
    PlayerBackend backend = session.backend();
    result.put("state", status.state().name().toLowerCase(java.util.Locale.ROOT));
    result.put("file", currentName);
    result.put("hash", currentHash);
    result.put("fileIndex", currentFile);
    result.put("backend", backend.name());
    result.put("note", note);
    result.put("positionMs", status.positionMillis());
    result.put("durationMs", status.durationMillis());
    result.put("buffering", status.buffering());
    result.put("bufferPercent", status.bufferPercent());
    result.put("volume", backend.volume() < 0 ? null : backend.volume());
    result.put("muted", backend.muted());
    result.put("speed", backend.speed());
    String hash = currentHash;
    if (status.buffering() && hash != null) {
      TorrentSession torrent = sessions.apply(hash);
      String waitingFor = torrent == null ? null : torrent.isRunning() ? session.waitingFor() : "resume";
      result.put("waitingFor", waitingFor);
      // no time is promised for data that nobody can send
      long estimate = torrent == null || waitingFor != null ? 0
          : session.bufferSeconds(torrent.getDownloadRateBytesPerSec());
      if (estimate > 0) {
        result.put("bufferEtaSeconds", estimate);
      }
      if (backend instanceof com.example.jtorrent.player.mpv.MpvBackend mpv) {
        mpv.showLoading(estimate);
      }
    }
    List<Object> ranges = new ArrayList<>();
    for (double[] range : status.downloaded()) {
      ranges.add(List.of(range[0], range[1]));
    }
    result.put("downloaded", ranges);
    result.put("audioTracks", tracksJson(backend.audioTracks()));
    result.put("subtitleTracks", tracksJson(backend.subtitleTracks()));
    result.put("error", error);
    return result;
  }

  /** The thread that opened the file is done with it; other readers of the same file are not concerned by a stop. */
  private static void finished(Opening mine) {
    if (mine.stream != null) {
      mine.stream.endOpening(mine.reads);
    }
  }

  private static List<Object> tracksJson(List<Track> tracks) {
    List<Object> list = new ArrayList<>();
    for (Track track : tracks) {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("id", track.id());
      map.put("label", track.label());
      map.put("language", track.language());
      map.put("selected", track.selected());
      map.put("external", track.external());
      list.add(map);
    }
    return list;
  }

  @Override
  public void close() {
    stop();
  }
}
