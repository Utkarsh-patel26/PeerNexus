package com.example.jtorrent.player;

import com.example.jtorrent.streaming.StreamProgress;
import com.example.jtorrent.streaming.StreamingManager.StreamingSession;
import java.util.List;

/**
 * Plays one file of a download while it is still being fetched: it gets the file ready (the index of an MP4 first),
 * starts the player on the stream, moves the downloader to the new position as soon as a seek is asked for, and reports
 * what has been downloaded and how full the buffer is.
 */
public final class PlaybackSession implements AutoCloseable {

  /** How many pieces after the current one count as "what playback needs next". */
  static final int NEEDED_PIECES = 8;
  /** How many bytes are asked for at the position a seek goes to. */
  static final int SEEK_WINDOW_BYTES = 4 * 1024 * 1024;

  /**
   * A subtitle file of the torrent that is offered to the player.
   *
   * @param title the name to show
   * @param url where the player reads it
   */
  public record SubtitleSource(String title, String url) {
  }

  /**
   * Where playback is.
   *
   * @param state the player's state
   * @param positionMillis the position
   * @param durationMillis the length, or -1
   * @param buffering whether playback waits for data
   * @param bufferPercent how much of the pieces needed next are downloaded, 0 to 100
   * @param downloaded the downloaded parts of the file as fractions of its length
   */
  public record Status(PlayerState state, long positionMillis, long durationMillis, boolean buffering,
      int bufferPercent, List<double[]> downloaded) {
  }

  private final StreamingSession stream;
  private volatile Runnable unsubscribe = () -> { };
  private final PlayerBackend backend;
  private final Object seekLock = new Object();
  private final Object closeLock = new Object();
  private boolean closed;
  private final String url;
  private final String fileName;
  private final List<SubtitleSource> subtitles;
  private volatile PlaybackPlanner.Plan plan;

  /**
   * Create a session. Nothing is fetched or played until {@link #start()}.
   *
   * @param stream the file's stream, or null for a file that is on disk completely
   * @param backend the player
   * @param url where the player reads the file
   * @param fileName the file's name
   * @param subtitles the subtitle files that go with it
   */
  public PlaybackSession(StreamingSession stream, PlayerBackend backend, String url, String fileName,
      List<SubtitleSource> subtitles) {
    this.stream = stream;
    this.backend = backend;
    this.url = url;
    this.fileName = fileName;
    this.subtitles = List.copyOf(subtitles);
  }

  /**
   * Get the file ready, open it in the player (paused) and offer the subtitle files.
   *
   * @return what the planner found
   * @throws Exception if the file cannot be prepared or opened
   */
  public PlaybackPlanner.Plan start() throws Exception {
    plan = stream == null ? new PlaybackPlanner.Plan(false, false, -1, 0) : PlaybackPlanner.prepare(stream, fileName);
    playback(backend.durationMillis());
    if (stream != null) {
      unsubscribe = backend.subscribe(event -> {
        if (event instanceof PlayerEvent.DurationChanged duration && duration.durationMillis() > 0) {
          playback(duration.durationMillis());
        }
      });
    }
    backend.load(url, 0);
    playback(backend.durationMillis());
    for (SubtitleSource subtitle : subtitles) {
      try {
        backend.offerSubtitle(subtitle.url(), subtitle.title());
      } catch (PlayerException e) {
        // a subtitle file the player cannot read is simply not offered
      }
    }
    return plan;
  }

  /**
   * What {@link #start()} found.
   *
   * @return the plan, or null before it ran
   */
  public PlaybackPlanner.Plan plan() {
    return plan;
  }

  /**
   * The player.
   *
   * @return the backend
   */
  public PlayerBackend backend() {
    return backend;
  }

  /**
   * Start or go on playing.
   *
   * @throws PlayerException if the player does not answer
   */
  public void play() throws PlayerException {
    backend.play();
  }

  /**
   * Stop playing.
   *
   * @throws PlayerException if the player does not answer
   */
  public void pause() throws PlayerException {
    backend.pause();
  }

  /**
   * Go to a time: the downloader is asked for the pieces there first, then the player is told to go.
   *
   * @param positionMillis the time
   * @throws PlayerException if the player does not answer
   */
  public void seek(long positionMillis) throws PlayerException {
    synchronized (seekLock) { // two seeks at once must not leave the download at one place and the player at the other
      prioritizeAt(positionMillis);
      backend.seek(positionMillis);
    }
  }

  /**
   * Go to a time and start playing from there once the data is in.
   *
   * @param positionMillis the time
   * @throws PlayerException if the player does not answer or the data does not arrive
   */
  public void seekAndPlay(long positionMillis) throws PlayerException {
    synchronized (seekLock) {
      prioritizeAt(positionMillis);
    }
    backend.seekAndPlay(positionMillis); // may wait for the data; a newer seek must not wait for it
  }

  private void prioritizeAt(long positionMillis) {
    if (stream != null) {
      playback(backend.durationMillis());
      stream.prioritize(byteAt(positionMillis), SEEK_WINDOW_BYTES);
    }
  }

  /**
   * Where the file is at a time, estimated from the length of the file in bytes and in time.
   *
   * @param positionMillis the time
   * @return the byte offset
   */
  long byteAt(long positionMillis) {
    long duration = backend.durationMillis();
    long size = stream == null ? -1 : stream.getFileSize();
    if (duration <= 0 || size <= 0) {
      return 0;
    }
    return Math.min(size - 1, (long) ((double) positionMillis / duration * size));
  }

  /** Why the data at the playhead cannot come now: {@code peers} (nobody is connected), {@code pieces} (no one has it). */
  String waitingFor() {
    StreamProgress progress = stream == null ? null : stream.progress();
    return progress == null ? null : progress.waitingFor(stream.bufferOffset(), NEEDED_PIECES);
  }

  long bufferSeconds(long rate) {
    StreamProgress progress = stream == null ? null : stream.progress();
    return progress == null ? 0 : progress.bufferSeconds(stream.bufferOffset(), NEEDED_PIECES, rate);
  }

  /**
   * Where playback is now.
   *
   * @return the status
   */
  public Status status() {
    long position = backend.positionMillis();
    StreamProgress progress = stream == null ? null : stream.progress();
    long offset = stream != null && backend.isBuffering() ? stream.bufferOffset() : -1;
    int percent = progress == null ? 100 : progress.percentReady(offset >= 0 ? offset : byteAt(position), NEEDED_PIECES);
    List<double[]> downloaded = progress == null ? List.of() : progress.downloadedFractions();
    boolean waiting = backend.isBuffering(); // the player says when it is stalled; the percentage is ours
    return new Status(backend.state(), position, backend.durationMillis(), waiting, percent, downloaded);
  }

  /** Tell the stream it is being played, unless this player is gone: another one may use the same stream by now. */
  private void playback(long durationMillis) {
    synchronized (closeLock) {
      if (stream != null && !closed) {
        stream.playback(durationMillis);
      }
    }
  }

  @Override
  public void close() {
    synchronized (closeLock) {
      if (closed) {
        return;
      }
      closed = true;
      unsubscribe.run();
      if (stream != null) {
        stream.endPlayback();
      }
    }
    backend.close();
  }
}
