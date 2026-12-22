package com.example.jtorrent.player;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Something that plays a video or audio file from a URL and that code can drive. The watch-party sync drives exactly
 * this interface, so the times are exact: positions are milliseconds, and {@link #seekAndPlay} starts playing at the
 * time it is given.
 */
public interface PlayerBackend extends AutoCloseable {

  /**
   * Which player this is, for messages ("mpv").
   *
   * @return the name
   */
  String name();

  /**
   * Open a file, paused, at a time. Returns when the file is loaded (its headers are read).
   *
   * @param url where to read it (an http URL of the stream server, or a file URL)
   * @param startMillis the time to open it at; 0 for the start
   * @throws PlayerException if it cannot be opened, or the player does not answer
   */
  void load(String url, long startMillis) throws PlayerException;

  /**
   * Start or go on playing.
   *
   * @throws PlayerException if the player does not answer
   */
  void play() throws PlayerException;

  /**
   * Stop playing and stay at this position.
   *
   * @throws PlayerException if the player does not answer
   */
  void pause() throws PlayerException;

  /**
   * Go to an exact time and keep playing or pausing as before. Returns when the player has accepted the move.
   *
   * @param positionMillis the time in milliseconds
   * @throws PlayerException if the player does not answer
   */
  void seek(long positionMillis) throws PlayerException;

  /**
   * Go to an exact time and start playing from there: it returns once playback is going again at that time, which
   * waits for the data of the new position to arrive.
   *
   * @param positionMillis the time in milliseconds
   * @throws PlayerException if the player does not answer or the data does not arrive
   */
  void seekAndPlay(long positionMillis) throws PlayerException;

  /**
   * Change how fast it plays.
   *
   * @param speed 1.0 is normal; 0.25 to 4.0 is accepted
   * @throws PlayerException if the speed is out of range or the player does not answer
   */
  void setSpeed(double speed) throws PlayerException;

  /**
   * Change the volume.
   *
   * @param percent 0 to 130
   * @throws PlayerException if it is out of range or the player does not answer
   */
  void setVolume(int percent) throws PlayerException;

  /**
   * Turn the sound off or on; the volume stays what it was.
   *
   * @param muted true for silence
   * @throws PlayerException if the player cannot or does not answer
   */
  default void setMuted(boolean muted) throws PlayerException {
    throw new PlayerException(name() + " cannot mute");
  }

  /**
   * The volume now, whoever changed it.
   *
   * @return 0 to 130, or -1 when it is not known
   */
  default int volume() {
    return -1;
  }

  /**
   * Whether the sound is off.
   *
   * @return true when muted
   */
  default boolean muted() {
    return false;
  }

  /**
   * The speed now, whoever changed it.
   *
   * @return 1.0 for normal
   */
  default double speed() {
    return 1;
  }

  /**
   * Where it is now, to the millisecond.
   *
   * @return milliseconds; 0 before a file is loaded
   */
  long positionMillis();

  /**
   * How long the file is.
   *
   * @return milliseconds, or -1 when not known
   */
  long durationMillis();

  /**
   * Where the player is in its life.
   *
   * @return the state
   */
  PlayerState state();

  /**
   * Whether playback is stopped for want of data.
   *
   * @return true while it waits
   */
  boolean isBuffering();

  /**
   * The audio tracks of the loaded file.
   *
   * @return the tracks; empty before a file is loaded
   */
  List<Track> audioTracks();

  /**
   * The subtitle tracks of the loaded file, including added ones.
   *
   * @return the tracks; empty before a file is loaded
   */
  List<Track> subtitleTracks();

  /**
   * Use an audio track.
   *
   * @param id the track's {@link Track#id()}
   * @throws PlayerException if there is no such track
   */
  void selectAudio(int id) throws PlayerException;

  /**
   * Use a subtitle track, or none.
   *
   * @param id the track's {@link Track#id()}, or -1 for no subtitles
   * @throws PlayerException if there is no such track
   */
  void selectSubtitle(int id) throws PlayerException;

  /**
   * Add a subtitle file (or a URL of one) to the loaded file and show it.
   *
   * @param locator a file path or an http URL
   * @param title the name to show in the menu
   * @throws PlayerException if it cannot be added
   */
  void addSubtitle(String locator, String title) throws PlayerException;

  /**
   * Add a subtitle file to the loaded file without showing it: it appears in the subtitle menu for the user to pick.
   *
   * @param locator a file path or an http URL
   * @param title the name to show in the menu
   * @throws PlayerException if it cannot be added
   */
  void offerSubtitle(String locator, String title) throws PlayerException;

  /**
   * Add a subtitle file from the computer.
   *
   * @param file the file
   * @throws PlayerException if it cannot be added
   */
  default void addSubtitle(Path file) throws PlayerException {
    addSubtitle(file.toAbsolutePath().toString(), file.getFileName().toString());
  }

  /**
   * Ask for the events. The listener is called on the player's own thread.
   *
   * @param listener what to call
   * @return a handle that removes the listener when run
   */
  Runnable subscribe(Consumer<PlayerEvent> listener);

  /** Stop playing and release the player. */
  @Override
  void close();
}
