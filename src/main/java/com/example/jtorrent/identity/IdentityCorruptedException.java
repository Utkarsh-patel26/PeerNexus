package com.example.jtorrent.identity;

import java.io.IOException;

/** The identity file exists but cannot be trusted. The caller decides whether to replace it. */
public class IdentityCorruptedException extends IOException {

  private static final long serialVersionUID = 1L;

  public IdentityCorruptedException(String message) {
    super(message);
  }

  public IdentityCorruptedException(String message, Throwable cause) {
    super(message, cause);
  }
}
