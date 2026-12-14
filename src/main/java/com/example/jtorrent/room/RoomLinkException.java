package com.example.jtorrent.room;

/** A room link that cannot be used; the message says why in words for the person who pasted it. */
public final class RoomLinkException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Create the exception.
   *
   * @param message what is wrong with the link
   */
  public RoomLinkException(String message) {
    super(message);
  }
}
