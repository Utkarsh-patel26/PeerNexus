package com.example.jtorrent.watchparty;

/** What the room does when a member's player has to wait for data. The host chooses. */
public enum BufferingPolicy {
  /** The whole room pauses until everybody can play, then goes on together. */
  PAUSE_ROOM,
  /** The room plays on; the member that waits seeks to the place the room has reached when its data arrives. */
  LAGGARD_CATCHES_UP
}
