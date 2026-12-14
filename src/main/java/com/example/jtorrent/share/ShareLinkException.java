package com.example.jtorrent.share;

/** A share link that cannot be used, with the reason in plain words. */
public class ShareLinkException extends IllegalArgumentException {

  private static final long serialVersionUID = 1L;

  public ShareLinkException(String message) {
    super(message);
  }
}
