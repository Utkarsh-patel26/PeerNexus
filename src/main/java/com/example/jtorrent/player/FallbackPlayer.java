package com.example.jtorrent.player;

/**
 * The player used when mpv is not installed. The window application registers one; the headless program has none, so
 * nothing of the window toolkit is reachable from it.
 */
public interface FallbackPlayer {

  /**
   * Whether the player can be used now (the window toolkit is running).
   *
   * @return true when {@link #create()} will work
   */
  boolean running();

  /**
   * Create the player.
   *
   * @return a new player
   */
  PlayerBackend create();
}
