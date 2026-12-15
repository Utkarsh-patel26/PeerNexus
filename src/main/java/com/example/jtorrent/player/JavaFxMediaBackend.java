package com.example.jtorrent.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.scene.media.AudioTrack;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.util.Duration;

/**
 * The fallback player, used when mpv is not installed: the JavaFX MediaPlayer. It plays MP4 (H.264 with AAC), M4V and
 * audio files (MP3, AAC, WAV, M4A, AIFF) and cannot select audio tracks or show subtitle files; a file it cannot play
 * is reported with a message that says what to install. The video is shown by a {@code MediaView} that the window
 * attaches to {@link #mediaPlayer()}.
 */
public final class JavaFxMediaBackend implements PlayerBackend {

  private static final long LOAD_SECONDS = 60;

  private final CopyOnWriteArrayList<Consumer<PlayerEvent>> listeners = new CopyOnWriteArrayList<>();
  private final AtomicReference<MediaPlayer> player = new AtomicReference<>();
  private volatile PlayerState state = PlayerState.IDLE;
  private volatile boolean buffering;
  private volatile List<Track> audio = List.of();

  /**
   * Whether the JavaFX MediaPlayer plays a file of this name.
   *
   * @param fileName the name or path
   * @return true for the formats it handles
   */
  public static boolean supports(String fileName) {
    return PlayableFiles.builtInPlayerSupports(fileName);
  }

  /**
   * This player as the fallback the window application registers with {@link PlayerFactory}.
   *
   * @return the fallback
   */
  public static FallbackPlayer asFallback() {
    return new FallbackPlayer() {
      @Override
      public boolean running() {
        return toolkitRunning();
      }

      @Override
      public PlayerBackend create() {
        return new JavaFxMediaBackend();
      }
    };
  }

  /**
   * Whether the JavaFX toolkit is running, which the player needs.
   *
   * @return true in the window application
   */
  public static boolean toolkitRunning() {
    try {
      Platform.runLater(() -> { });
      return true;
    } catch (IllegalStateException | NoClassDefFoundError e) {
      return false;
    }
  }

  /**
   * The JavaFX player of the loaded file, for a {@code MediaView}.
   *
   * @return the player, or null before a file is loaded
   */
  public MediaPlayer mediaPlayer() {
    return player.get();
  }

  @Override
  public String name() {
    return "JavaFX MediaPlayer";
  }

  private <T> T onFx(java.util.concurrent.Callable<T> task) throws PlayerException {
    if (Platform.isFxApplicationThread()) {
      try {
        return task.call();
      } catch (PlayerException e) {
        throw e;
      } catch (Exception e) {
        throw new PlayerException(friendly(e), e);
      }
    }
    java.util.concurrent.CompletableFuture<T> result = new java.util.concurrent.CompletableFuture<>();
    Platform.runLater(() -> {
      try {
        result.complete(task.call());
      } catch (Exception e) {
        result.completeExceptionally(e);
      }
    });
    try {
      return result.get(LOAD_SECONDS, TimeUnit.SECONDS);
    } catch (java.util.concurrent.ExecutionException e) {
      if (e.getCause() instanceof PlayerException failure) {
        throw failure;
      }
      throw new PlayerException(friendly(e.getCause()), e.getCause());
    } catch (java.util.concurrent.TimeoutException e) {
      throw new PlayerException("The player did not answer");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new PlayerException("Interrupted", e);
    }
  }

  private static String friendly(Throwable error) {
    String message = error.getMessage() == null ? error.toString() : error.getMessage();
    return "The built-in player cannot play this file (" + message + "). Install mpv to play more formats.";
  }

  @Override
  public void load(String url, long startMillis) throws PlayerException {
    CountDownLatch ready = new CountDownLatch(1);
    AtomicReference<String> failure = new AtomicReference<>();
    setState(PlayerState.LOADING);
    onFx(() -> {
      MediaPlayer old = player.getAndSet(null);
      if (old != null) {
        old.dispose();
      }
      Media media = new Media(url);
      MediaPlayer created = new MediaPlayer(media);
      created.setAutoPlay(false);
      created.setOnReady(() -> {
        audio = tracksOf(media);
        ready.countDown();
      });
      created.setOnError(() -> {
        failure.set(friendly(created.getError()));
        ready.countDown();
      });
      media.setOnError(() -> {
        failure.set(friendly(media.getError()));
        ready.countDown();
      });
      wire(created, media);
      player.set(created);
      return null;
    });
    try {
      if (!ready.await(LOAD_SECONDS, TimeUnit.SECONDS)) {
        throw new PlayerException("The built-in player did not open the file in time");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new PlayerException("Interrupted while the file was opening", e);
    }
    if (failure.get() != null) {
      setState(PlayerState.IDLE);
      fire(new PlayerEvent.Failed(failure.get()));
      throw new PlayerException(failure.get());
    }
    setState(PlayerState.PAUSED);
    fire(new PlayerEvent.Loaded(durationMillis()));
    fire(new PlayerEvent.TracksChanged(audio, List.of()));
    if (startMillis > 0) {
      seek(startMillis);
    }
  }

  private static List<Track> tracksOf(Media media) {
    List<Track> tracks = new ArrayList<>();
    int id = 1;
    for (javafx.scene.media.Track track : media.getTracks()) {
      if (track instanceof AudioTrack audioTrack) {
        tracks.add(new Track(id++, audioTrack.getName() == null ? "" : audioTrack.getName(),
            audioTrack.getLocale() == null ? "" : audioTrack.getLocale().getISO3Language(), "", tracks.isEmpty(), false));
      }
    }
    return tracks;
  }

  private void wire(MediaPlayer created, Media media) {
    created.statusProperty().addListener((observable, before, now) -> {
      switch (now) {
        case PLAYING -> {
          buffering = false;
          setState(PlayerState.PLAYING);
        }
        case PAUSED, READY, STOPPED -> {
          if (state == PlayerState.PLAYING || state == PlayerState.PAUSED) {
            setState(PlayerState.PAUSED);
          }
        }
        case STALLED -> {
          buffering = true;
          fire(new PlayerEvent.Buffering(true, -1));
        }
        case HALTED -> {
          fire(new PlayerEvent.Failed(friendly(created.getError())));
          setState(PlayerState.FAILED);
        }
        default -> {
        }
      }
      if (before == MediaPlayer.Status.STALLED && now != MediaPlayer.Status.STALLED) {
        buffering = false;
        fire(new PlayerEvent.Buffering(false, 100));
      }
    });
    created.currentTimeProperty().addListener((observable, before, now) ->
        fire(new PlayerEvent.PositionChanged(Math.round(now.toMillis()))));
    media.durationProperty().addListener((observable, before, now) ->
        fire(new PlayerEvent.DurationChanged(now.isUnknown() ? -1 : Math.round(now.toMillis()))));
    created.rateProperty().addListener((observable, before, now) ->
        fire(new PlayerEvent.SpeedChanged(now.doubleValue())));
    created.volumeProperty().addListener((observable, before, now) ->
        fire(new PlayerEvent.VolumeChanged((int) Math.round(now.doubleValue() * 100))));
    created.setOnEndOfMedia(() -> {
      setState(PlayerState.ENDED);
      fire(new PlayerEvent.Ended());
    });
  }

  private MediaPlayer current() throws PlayerException {
    MediaPlayer current = player.get();
    if (current == null) {
      throw new PlayerException("No file is loaded");
    }
    return current;
  }

  @Override
  public void play() throws PlayerException {
    MediaPlayer current = current();
    onFx(() -> {
      current.play();
      return null;
    });
  }

  @Override
  public void pause() throws PlayerException {
    MediaPlayer current = current();
    onFx(() -> {
      current.pause();
      return null;
    });
  }

  @Override
  public void seek(long positionMillis) throws PlayerException {
    if (positionMillis < 0) {
      throw new PlayerException("The position cannot be negative");
    }
    MediaPlayer current = current();
    onFx(() -> {
      current.seek(Duration.millis(positionMillis));
      return null;
    });
  }

  @Override
  public void seekAndPlay(long positionMillis) throws PlayerException {
    seek(positionMillis);
    MediaPlayer current = current();
    CountDownLatch there = new CountDownLatch(1);
    javafx.beans.value.ChangeListener<Duration> listener = (observable, before, now) -> {
      if (Math.abs(now.toMillis() - positionMillis) <= 250) {
        there.countDown();
      }
    };
    onFx(() -> {
      current.currentTimeProperty().addListener(listener);
      if (Math.abs(current.getCurrentTime().toMillis() - positionMillis) <= 250) {
        there.countDown();
      }
      return null;
    });
    try {
      if (!there.await(LOAD_SECONDS, TimeUnit.SECONDS)) {
        throw new PlayerException("The data at that position did not arrive in time");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new PlayerException("Interrupted while seeking", e);
    } finally {
      onFx(() -> {
        current.currentTimeProperty().removeListener(listener);
        return null;
      });
    }
    play();
  }

  @Override
  public void setSpeed(double speed) throws PlayerException {
    if (!(speed >= 0.25 && speed <= 4.0)) {
      throw new PlayerException("The speed must be between 0.25 and 4");
    }
    MediaPlayer current = current();
    onFx(() -> {
      current.setRate(speed);
      return null;
    });
  }

  @Override
  public void setVolume(int percent) throws PlayerException {
    if (percent < 0 || percent > 100) {
      throw new PlayerException("The built-in player's volume must be between 0 and 100");
    }
    MediaPlayer current = current();
    onFx(() -> {
      current.setVolume(percent / 100.0);
      return null;
    });
  }

  @Override
  public long positionMillis() {
    MediaPlayer current = player.get();
    return current == null ? 0 : Math.round(current.getCurrentTime().toMillis());
  }

  @Override
  public long durationMillis() {
    MediaPlayer current = player.get();
    if (current == null || current.getMedia() == null || current.getMedia().getDuration().isUnknown()) {
      return -1;
    }
    return Math.round(current.getMedia().getDuration().toMillis());
  }

  @Override
  public PlayerState state() {
    return state;
  }

  @Override
  public boolean isBuffering() {
    return buffering;
  }

  @Override
  public List<Track> audioTracks() {
    return audio;
  }

  @Override
  public List<Track> subtitleTracks() {
    return List.of();
  }

  @Override
  public void selectAudio(int id) throws PlayerException {
    throw new PlayerException("The built-in player cannot switch audio tracks. Install mpv for that.");
  }

  @Override
  public void selectSubtitle(int id) throws PlayerException {
    throw new PlayerException("The built-in player cannot show subtitles. Install mpv for that.");
  }

  @Override
  public void addSubtitle(String locator, String title) throws PlayerException {
    throw new PlayerException("The built-in player cannot show subtitle files. Install mpv for that.");
  }

  @Override
  public void offerSubtitle(String locator, String title) throws PlayerException {
    throw new PlayerException("The built-in player cannot show subtitle files. Install mpv for that.");
  }

  @Override
  public Runnable subscribe(Consumer<PlayerEvent> listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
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
        // a listener that fails does not stop the player
      }
    }
  }

  @Override
  public void close() {
    MediaPlayer old = player.getAndSet(null);
    state = PlayerState.IDLE;
    if (old != null) {
      try {
        Platform.runLater(old::dispose);
      } catch (IllegalStateException e) {
        // the toolkit is gone already
      }
    }
  }
}
