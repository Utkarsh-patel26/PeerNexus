package com.example.jtorrent.player;

/** Where a player is in its life. */
public enum PlayerState {
  /** Nothing loaded yet. */
  IDLE,
  /** A file is being opened. */
  LOADING,
  /** A file is loaded and not playing. */
  PAUSED,
  /** A file is playing (it may be waiting for data: see {@link PlayerEvent.Buffering}). */
  PLAYING,
  /** The end of the file was reached. */
  ENDED,
  /** The player failed; it cannot be used any more. */
  FAILED
}
