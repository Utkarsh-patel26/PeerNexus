package com.example.jtorrent.storage;

import java.io.IOException;

/** The download needs more room than the disk has. */
public class InsufficientDiskSpaceException extends IOException {

  private static final long serialVersionUID = 1L;

  public InsufficientDiskSpaceException(String message) {
    super(message);
  }
}
