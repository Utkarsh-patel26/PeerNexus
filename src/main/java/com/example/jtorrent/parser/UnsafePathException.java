package com.example.jtorrent.parser;

/** A file path in a torrent that must never be written: it would leave the download folder or is not a path at all. */
public class UnsafePathException extends IllegalArgumentException {

  private static final long serialVersionUID = 1L;

  public UnsafePathException(String message) {
    super(message);
  }
}
