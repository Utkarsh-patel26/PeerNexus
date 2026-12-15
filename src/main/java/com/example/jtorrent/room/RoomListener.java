package com.example.jtorrent.room;

/** Receives what happens in a room. */
@FunctionalInterface
public interface RoomListener {

  /**
   * Something happened.
   *
   * @param event what it was
   */
  void onEvent(RoomEvent event);
}
