package com.example.jtorrent.player.mpv;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.player.PlayerBackend;
import com.example.jtorrent.player.PlayerEvent;
import com.example.jtorrent.player.PlayerException;
import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.player.Track;
import com.example.jtorrent.util.Json;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Plays with mpv, which runs as a separate program and is driven over its JSON IPC. mpv is never linked into this
 * application: only its command line and its IPC are used.
 */
public final class MpvBackend implements PlayerBackend {

  private static final Logger LOGGER = Logger.getLogger(MpvBackend.class);

  private static final int OBS_TIME = 1;
  private static final int OBS_DURATION = 2;
  private static final int OBS_PAUSE = 3;
  private static final int OBS_CACHE_PAUSE = 4;
  private static final int OBS_CACHE_PERCENT = 5;
  private static final int OBS_SPEED = 6;
  private static final int OBS_VOLUME = 7;
  private static final int OBS_TRACKS = 8;
  private static final int OBS_EOF = 9;
  private static final int OBS_MUTE = 10;

  /** How long the player is given for each of the waits. */
  public record Timeouts(Duration command, Duration load, Duration seek) {
    /**
     * The usual times: a command is answered at once, a file opens within a minute (the first pieces of a download
     * may still be coming), a seek completes within a minute.
     *
     * @return the times
     */
    public static Timeouts normal() {
      return new Timeouts(Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(60));
    }
  }

  private final MpvProcess process;
  private final Timeouts timeouts;
  private final CopyOnWriteArrayList<Consumer<PlayerEvent>> listeners = new CopyOnWriteArrayList<>();
  private final ExecutorService commands = Executors.newSingleThreadExecutor(r -> {
    Thread thread = new Thread(r, "mpv-commands");
    thread.setDaemon(true);
    return thread;
  });
  private final IpcTransport.Connection commandConnection;
  private final BufferedReader commandReader;
  private final IpcTransport.Connection eventConnection;
  private long nextRequest = 1;

  private volatile PlayerState state = PlayerState.IDLE;
  private volatile long positionMillis;
  private volatile long durationMillis = -1;
  private volatile boolean paused = true;
  private volatile boolean buffering;
  private volatile boolean seeking;
  /** Where the seek under way goes, or -1: mpv may still tell the old time until it is there. */
  private volatile long seekTarget = -1;
  private final Object seekLock = new Object();
  private final Object playLock = new Object();
  /** Changes when a newer request decides whether to play, so that an overtaken {@link #seekAndPlay} does not. */
  private long playRequests;
  private long displayedSeconds = -1;
  private volatile int bufferPercent = -1;
  private volatile int volume = -1;
  private volatile boolean muted;
  private volatile double speed = 1;
  private volatile List<Track> audio = List.of();
  private volatile List<Track> subtitles = List.of();
  private volatile boolean closing;
  private volatile boolean failed;
  private volatile CountDownLatch loaded = new CountDownLatch(0);
  private final AtomicReference<String> loadFailure = new AtomicReference<>();
  private final AtomicReference<CountDownLatch> restart = new AtomicReference<>();
  /** Whether mpv announced the seek we wait for: a {@code playback-restart} from before it is not its end. */
  private final java.util.concurrent.atomic.AtomicBoolean seekStarted = new java.util.concurrent.atomic.AtomicBoolean();

  /**
   * Connect to a running mpv.
   *
   * @param transport how to reach its IPC server
   * @param process the mpv process
   * @param timeouts the waits
   * @throws PlayerException if it cannot be reached
   */
  public MpvBackend(IpcTransport transport, MpvProcess process, Timeouts timeouts) throws PlayerException {
    this.process = process;
    this.timeouts = timeouts;
    try {
      this.commandConnection = transport.open();
      this.commandReader = new BufferedReader(
          new InputStreamReader(commandConnection.in(), StandardCharsets.UTF_8));
      this.eventConnection = transport.open();
    } catch (IOException e) {
      process.kill();
      throw new PlayerException("Cannot connect to mpv: " + e.getMessage(), e);
    }
    try {
      observeAndListen();
    } catch (IOException e) {
      close();
      throw new PlayerException("Cannot talk to mpv: " + e.getMessage(), e);
    }
  }

  // ---- connection -------------------------------------------------------------------------------------------

  private void observeAndListen() throws IOException {
    Object[][] observed = {{OBS_TIME, "time-pos"}, {OBS_DURATION, "duration"}, {OBS_PAUSE, "pause"},
        {OBS_CACHE_PAUSE, "paused-for-cache"}, {OBS_CACHE_PERCENT, "cache-buffering-state"},
        {OBS_SPEED, "speed"}, {OBS_VOLUME, "volume"}, {OBS_TRACKS, "track-list"}, {OBS_EOF, "eof-reached"},
        {OBS_MUTE, "mute"}};
    StringBuilder requests = new StringBuilder();
    for (Object[] property : observed) {
      requests.append(Json.write(Map.of("command", List.of("observe_property", property[0], property[1]))))
          .append('\n');
    }
    eventConnection.out().write(requests.toString().getBytes(StandardCharsets.UTF_8));
    eventConnection.out().flush();
    BufferedReader reader = new BufferedReader(new InputStreamReader(eventConnection.in(), StandardCharsets.UTF_8));
    Thread thread = new Thread(() -> readEvents(reader), "mpv-events");
    thread.setDaemon(true);
    thread.start();
  }

  private void readEvents(BufferedReader reader) {
    try {
      String line;
      while ((line = reader.readLine()) != null) {
        try {
          if (Json.parse(line) instanceof Map<?, ?> message) {
            handle(message);
          }
        } catch (RuntimeException e) {
          LOGGER.warn("mpv sent something that was not understood (%s): %s", e.getMessage(), line);
        }
      }
    } catch (IOException e) {
      // the connection ended; handled below
    }
    if (!closing) {
      fail(process.isAlive() ? "mpv closed the connection" : "mpv stopped" + describeOutput());
    }
  }

  private String describeOutput() {
    String output = process.lastOutput();
    return output.isBlank() ? "" : ": " + output.strip();
  }

  private void handle(Map<?, ?> message) {
    Object event = message.get("event");
    if (event == null) {
      return; // the answer to a command that was sent on this connection
    }
    switch (String.valueOf(event)) {
      case "property-change" -> propertyChanged(message);
      case "file-loaded" -> {
        // the state first: load() returns as soon as the latch opens and its caller reads the state
        setState(paused ? PlayerState.PAUSED : PlayerState.PLAYING);
        loaded.countDown();
        fire(new PlayerEvent.Loaded(durationMillis));
      }
      case "seek" -> {
        seekStarted.set(true);
        seeking = true;
        showLoading(0);
      }
      case "playback-restart" -> {
        seeking = false;
        if (seekStarted.get()) {
          seekTarget = -1;
        }
        showLoading(0);
        CountDownLatch waiting = restart.get();
        if (waiting != null && seekStarted.get()) {
          waiting.countDown();
        }
      }
      case "end-file" -> {
        seeking = false;
        seekTarget = -1;
        buffering = false;
        showLoading(0);
        endOfFile(message);
      }
      default -> {
        // the other events (start-file, seek, idle, audio-reconfig and so on) need no action
      }
    }
  }

  private void endOfFile(Map<?, ?> message) {
    String reason = String.valueOf(message.get("reason"));
    if ("error".equals(reason)) {
      Object detail = message.get("file_error");
      String text = "mpv could not play this file" + (detail == null ? "" : ": " + detail);
      loadFailure.set(text);
      // announce first: the load that is waiting returns the moment a latch opens, and its caller then looks at the state
      fire(new PlayerEvent.Failed(text));
      setState(PlayerState.IDLE); // this file failed; the player can open another
      loaded.countDown();
      CountDownLatch waiting = restart.get();
      if (waiting != null) {
        waiting.countDown();
      }
    }
  }

  private void propertyChanged(Map<?, ?> message) {
    Object data = message.get("data");
    int id = message.get("id") instanceof Number number ? number.intValue() : -1;
    switch (id) {
      case OBS_TIME -> {
        if (data instanceof Number seconds) {
          positionMillis = Math.round(seconds.doubleValue() * 1000);
          fire(new PlayerEvent.PositionChanged(positionMillis));
        }
      }
      case OBS_DURATION -> {
        long millis = data instanceof Number seconds ? Math.round(seconds.doubleValue() * 1000) : -1;
        if (millis != durationMillis) {
          durationMillis = millis;
          fire(new PlayerEvent.DurationChanged(millis));
        }
      }
      case OBS_PAUSE -> {
        paused = Boolean.TRUE.equals(data);
        if (state == PlayerState.PAUSED || state == PlayerState.PLAYING) {
          setState(paused ? PlayerState.PAUSED : PlayerState.PLAYING);
        }
      }
      case OBS_CACHE_PAUSE -> {
        boolean waiting = Boolean.TRUE.equals(data);
        buffering = waiting;
        showLoading(0);
        fire(new PlayerEvent.Buffering(isBuffering(), bufferPercent));
      }
      case OBS_CACHE_PERCENT -> {
        bufferPercent = data instanceof Number percent ? percent.intValue() : -1;
        if (buffering) {
          fire(new PlayerEvent.Buffering(true, bufferPercent));
        }
      }
      case OBS_SPEED -> {
        if (data instanceof Number value) {
          speed = value.doubleValue();
          fire(new PlayerEvent.SpeedChanged(speed));
        }
      }
      case OBS_VOLUME -> {
        if (data instanceof Number value) {
          volume = (int) Math.round(value.doubleValue());
          fire(new PlayerEvent.VolumeChanged(volume));
        }
      }
      case OBS_MUTE -> muted = Boolean.TRUE.equals(data);
      case OBS_TRACKS -> tracksChanged(data);
      case OBS_EOF -> {
        if (Boolean.TRUE.equals(data)) {
          setState(PlayerState.ENDED);
          fire(new PlayerEvent.Ended());
        } else if (state == PlayerState.ENDED) {
          setState(paused ? PlayerState.PAUSED : PlayerState.PLAYING);
        }
      }
      default -> {
        // not a property that was asked for
      }
    }
  }

  private void tracksChanged(Object data) {
    List<Track> newAudio = new ArrayList<>();
    List<Track> newSubtitles = new ArrayList<>();
    if (data instanceof List<?> list) {
      for (Object item : list) {
        if (!(item instanceof Map<?, ?> map) || !(map.get("id") instanceof Number id)) {
          continue;
        }
        Track track = new Track(id.intValue(), text(map.get("title")), text(map.get("lang")),
            text(map.get("codec")), Boolean.TRUE.equals(map.get("selected")),
            Boolean.TRUE.equals(map.get("external")));
        String type = text(map.get("type"));
        if (type.equals("audio")) {
          newAudio.add(track);
        } else if (type.equals("sub")) {
          newSubtitles.add(track);
        }
      }
    }
    audio = List.copyOf(newAudio);
    subtitles = List.copyOf(newSubtitles);
    fire(new PlayerEvent.TracksChanged(audio, subtitles));
  }

  private static String text(Object value) {
    return value == null ? "" : String.valueOf(value);
  }

  private void setState(PlayerState next) {
    if (state == PlayerState.FAILED || state == next) {
      return;
    }
    state = next;
    fire(new PlayerEvent.StateChanged(next));
  }

  private void fire(PlayerEvent event) {
    for (Consumer<PlayerEvent> listener : listeners) {
      try {
        listener.accept(event);
      } catch (RuntimeException e) {
        LOGGER.warn("A player listener failed: %s", e.toString());
      }
    }
  }

  private void fail(String message) {
    if (failed || closing) {
      return;
    }
    failed = true;
    loadFailure.compareAndSet(null, message);
    loaded.countDown();
    CountDownLatch waiting = restart.get();
    if (waiting != null) {
      waiting.countDown();
    }
    fire(new PlayerEvent.Failed(message));
    setState(PlayerState.FAILED);
    shutDown();
  }

  // ---- commands ---------------------------------------------------------------------------------------------

  // The player is raised only on launch. Leave normal window stacking intact afterwards.
  void releaseInitialTopmost() {
    java.util.concurrent.CompletableFuture.delayedExecutor(1200, TimeUnit.MILLISECONDS)
        .execute(() -> displayCommand("set_property", "ontop", false));
  }

  /** Update the video window without blocking mpv's event reader on a command. */
  public synchronized void showLoading(long seconds) {
    long next = isBuffering() ? seconds : -1;
    if (displayedSeconds == next) {
      return;
    }
    displayedSeconds = next;
    String text = next > 0 ? "Loading... about " + next + "s of buffering" : "Loading...";
    displayCommand("show-text", next < 0 ? "" : text, next < 0 ? 1 : 3600000);
  }

  private void displayCommand(Object... args) {
    if (closing || failed) {
      return;
    }
    try {
      commands.submit(() -> {
        try {
          exchange(args);
        } catch (IOException | PlayerException ignored) {
          // Optional on-screen information must not interrupt playback.
        }
      });
    } catch (java.util.concurrent.RejectedExecutionException ignored) {
      // The player was closed while the event was in flight.
    }
  }

  private Object command(Object... arguments) throws PlayerException {
    if (failed || closing) {
      throw new PlayerException("The player is not running");
    }
    Future<Object> reply = commands.submit(() -> exchange(arguments));
    try {
      return reply.get(timeouts.command().toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      fail("mpv did not answer");
      throw new PlayerException("mpv did not answer");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new PlayerException("Interrupted while waiting for mpv", e);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof PlayerException failure) {
        throw failure;
      }
      fail("The connection to mpv failed: " + e.getCause().getMessage());
      throw new PlayerException("The connection to mpv failed: " + e.getCause().getMessage(), e.getCause());
    }
  }

  /** Runs on the command thread only: write one command and read until its answer. */
  private Object exchange(Object[] arguments) throws IOException, PlayerException {
    long id = nextRequest++;
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("command", List.of(arguments));
    request.put("request_id", id);
    commandConnection.out().write((Json.write(request) + "\n").getBytes(StandardCharsets.UTF_8));
    commandConnection.out().flush();
    String line;
    while ((line = commandReader.readLine()) != null) {
      Object parsed = Json.parse(line);
      if (parsed instanceof Map<?, ?> map && map.get("request_id") instanceof Number number
          && number.longValue() == id) {
        Object error = map.get("error");
        if (error != null && !"success".equals(error)) {
          throw new PlayerException("mpv: " + error);
        }
        return map.get("data");
      }
    }
    throw new IOException("mpv closed the connection");
  }

  private static String seconds(long millis) {
    return String.format(Locale.ROOT, "%.3f", millis / 1000.0);
  }

  // ---- PlayerBackend ----------------------------------------------------------------------------------------

  @Override
  public String name() {
    return "mpv";
  }

  @Override
  public void load(String url, long startMillis) throws PlayerException {
    if (startMillis < 0) {
      throw new PlayerException("The start time cannot be negative");
    }
    loaded = new CountDownLatch(1);
    loadFailure.set(null);
    setState(PlayerState.LOADING);
    command("set_property", "pause", true);
    command("loadfile", url, "replace");
    try {
      if (!loaded.await(timeouts.load().toMillis(), TimeUnit.MILLISECONDS)) {
        throw new PlayerException("mpv did not open the file in time");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new PlayerException("Interrupted while the file was opening", e);
    }
    String failure = loadFailure.get();
    if (failure != null) {
      throw new PlayerException(failure);
    }
    if (startMillis > 0) {
      seekAndWait(startMillis);
    }
  }

  @Override
  public void play() throws PlayerException {
    command("set_property", "pause", false);
  }

  @Override
  public void pause() throws PlayerException {
    synchronized (playLock) {
      playRequests++;
      command("set_property", "pause", true);
    }
  }

  @Override
  public void seek(long positionMillis) throws PlayerException {
    requireNonNegative(positionMillis);
    sendSeek(positionMillis);
  }

  private void sendSeek(long positionMillis) throws PlayerException {
    synchronized (seekLock) {
      seekStarted.set(false);
      seekTarget = positionMillis;
      try {
        command("seek", seconds(positionMillis), "absolute+exact");
      } catch (PlayerException e) {
        seekTarget = -1;
        throw e;
      }
    }
  }

  @Override
  public void seekAndPlay(long positionMillis) throws PlayerException {
    requireNonNegative(positionMillis);
    long mine;
    synchronized (playLock) {
      mine = ++playRequests;
    }
    seekAndWait(positionMillis);
    synchronized (playLock) {
      if (mine == playRequests) {
        command("set_property", "pause", false);
      }
    }
  }

  private void seekAndWait(long positionMillis) throws PlayerException {
    CountDownLatch done = new CountDownLatch(1);
    CountDownLatch overtaken = restart.getAndSet(done);
    if (overtaken != null) {
      overtaken.countDown(); // its place is not wanted any more
    }
    try {
      sendSeek(positionMillis);
      if (!done.await(timeouts.seek().toMillis(), TimeUnit.MILLISECONDS)) {
        throw new PlayerException("The data at " + seconds(positionMillis) + " s did not arrive in time");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new PlayerException("Interrupted while seeking", e);
    } finally {
      restart.compareAndSet(done, null);
    }
    String failure = loadFailure.get();
    if (failure != null) {
      throw new PlayerException(failure);
    }
  }

  private static void requireNonNegative(long millis) throws PlayerException {
    if (millis < 0) {
      throw new PlayerException("The position cannot be negative");
    }
  }

  @Override
  public void setSpeed(double speed) throws PlayerException {
    if (!(speed >= 0.25 && speed <= 4.0)) {
      throw new PlayerException("The speed must be between 0.25 and 4");
    }
    command("set_property", "speed", speed);
    this.speed = speed;
  }

  @Override
  public void setVolume(int percent) throws PlayerException {
    if (percent < 0 || percent > 130) {
      throw new PlayerException("The volume must be between 0 and 130");
    }
    command("set_property", "volume", percent);
    volume = percent;
  }

  @Override
  public void setMuted(boolean muted) throws PlayerException {
    command("set_property", "mute", muted);
    this.muted = muted;
  }

  @Override
  public int volume() {
    return volume;
  }

  @Override
  public boolean muted() {
    return muted;
  }

  @Override
  public double speed() {
    return speed;
  }

  @Override
  public long positionMillis() {
    if (state == PlayerState.IDLE || state == PlayerState.LOADING || state == PlayerState.FAILED) {
      return state == PlayerState.FAILED ? positionMillis : 0;
    }
    long target = seekTarget;
    if (target >= 0) {
      return target;
    }
    try {
      if (command("get_property", "time-pos") instanceof Number seconds) {
        positionMillis = Math.round(seconds.doubleValue() * 1000);
      }
    } catch (PlayerException e) {
      // not available at this moment (between files, or while seeking): the last known position is the answer
    }
    return positionMillis;
  }

  @Override
  public long durationMillis() {
    return durationMillis;
  }

  @Override
  public PlayerState state() {
    return state;
  }

  @Override
  public boolean isBuffering() {
    return buffering || seeking;
  }

  @Override
  public List<Track> audioTracks() {
    return audio;
  }

  @Override
  public List<Track> subtitleTracks() {
    return subtitles;
  }

  @Override
  public void selectAudio(int id) throws PlayerException {
    if (audio.stream().noneMatch(track -> track.id() == id)) {
      throw new PlayerException("This file has no audio track " + id);
    }
    command("set_property", "aid", id);
  }

  @Override
  public void selectSubtitle(int id) throws PlayerException {
    if (id < 0) {
      command("set_property", "sid", "no");
      return;
    }
    if (subtitles.stream().noneMatch(track -> track.id() == id)) {
      throw new PlayerException("This file has no subtitle track " + id);
    }
    command("set_property", "sid", id);
  }

  @Override
  public void addSubtitle(String locator, String title) throws PlayerException {
    command("sub-add", locator, "select", title);
  }

  @Override
  public void offerSubtitle(String locator, String title) throws PlayerException {
    command("sub-add", locator, "auto", title);
  }

  @Override
  public Runnable subscribe(Consumer<PlayerEvent> listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  @Override
  public void close() {
    if (closing) {
      return;
    }
    closing = true;
    loadFailure.compareAndSet(null, "The player was closed");
    loaded.countDown(); // whoever waits for a file or a place must not wait for the data any more
    CountDownLatch waiting = restart.get();
    if (waiting != null) {
      waiting.countDown();
    }
    try {
      commands.submit(() -> {
        commandConnection.out().write("{\"command\":[\"quit\"]}\n".getBytes(StandardCharsets.UTF_8));
        commandConnection.out().flush();
        return null;
      }).get(1, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException | TimeoutException | RuntimeException e) {
      // it is killed below
    }
    shutDown();
  }

  private void shutDown() {
    process.kill();
    commands.shutdownNow();
    closeQuietly(commandConnection);
    closeQuietly(eventConnection);
  }

  private static void closeQuietly(IpcTransport.Connection connection) {
    try {
      connection.close();
    } catch (IOException e) {
      // already closed
    }
  }
}
