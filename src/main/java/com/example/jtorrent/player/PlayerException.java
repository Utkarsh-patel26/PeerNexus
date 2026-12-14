package com.example.jtorrent.player;

/** A player command could not be carried out. */
public class PlayerException extends Exception {
  private static final long serialVersionUID = 1L;

  /**
   * Create the exception.
   *
   * @param message what went wrong
   */
  public PlayerException(String message) {
    super(message);
  }

  /**
   * Create the exception.
   *
   * @param message what went wrong
   * @param cause why
   */
  public PlayerException(String message, Throwable cause) {
    super(message, cause);
  }
}
