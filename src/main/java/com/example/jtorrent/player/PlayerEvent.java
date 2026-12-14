package com.example.jtorrent.player;

import java.util.List;

/** What a player reports. Listeners are called on the player's own thread: they must not block. */
public sealed interface PlayerEvent {

  /**
   * A file was opened and can be played.
   *
   * @param durationMillis its length, or -1 when it is not known (a stream whose end is not known yet)
   */
  record Loaded(long durationMillis) implements PlayerEvent {
  }

  /**
   * The player went from one state to another.
   *
   * @param state the new state
   */
  record StateChanged(PlayerState state) implements PlayerEvent {
  }

  /**
   * The playing position moved.
   *
   * @param positionMillis the position in milliseconds
   */
  record PositionChanged(long positionMillis) implements PlayerEvent {
  }

  /**
   * The length of the file is now known or has changed.
   *
   * @param durationMillis its length in milliseconds
   */
  record DurationChanged(long durationMillis) implements PlayerEvent {
  }

  /**
   * Playback waits for data (or goes on again).
   *
   * @param active true while playback is stopped for want of data
   * @param percent how full the buffer is, 0 to 100 (-1 when the player does not say)
   */
  record Buffering(boolean active, int percent) implements PlayerEvent {
  }

  /**
   * The tracks of the file are known or changed.
   *
   * @param audio the audio tracks
   * @param subtitles the subtitle tracks
   */
  record TracksChanged(List<Track> audio, List<Track> subtitles) implements PlayerEvent {
  }

  /**
   * The speed changed.
   *
   * @param speed 1.0 is normal
   */
  record SpeedChanged(double speed) implements PlayerEvent {
  }

  /**
   * The volume changed.
   *
   * @param percent 0 to 130
   */
  record VolumeChanged(int percent) implements PlayerEvent {
  }

  /** The end of the file was reached. */
  record Ended() implements PlayerEvent {
  }

  /**
   * Something went wrong. After a failure that ends playback the state is {@link PlayerState#FAILED}.
   *
   * @param message what happened, in words for a person
   */
  record Failed(String message) implements PlayerEvent {
  }
}
