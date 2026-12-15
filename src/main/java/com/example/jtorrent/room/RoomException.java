package com.example.jtorrent.room;

/** A room action that cannot be done; the message says why in words for the person who asked. */
public final class RoomException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Create the exception.
   *
   * @param message why it cannot be done
   */
  public RoomException(String message) {
    super(message);
  }

  /**
   * Create the exception.
   *
   * @param message why it cannot be done
   * @param cause what failed underneath
   */
  public RoomException(String message, Throwable cause) {
    super(message, cause);
  }
}
