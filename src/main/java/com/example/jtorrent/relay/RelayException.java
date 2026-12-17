package com.example.jtorrent.relay;

import java.io.IOException;

/** The relay refused or ended something; {@link #code()} is one of the {@code RelayFrame.ERR_} codes. */
public class RelayException extends IOException {

  private static final long serialVersionUID = 1L;

  private final int code;

  public RelayException(int code, String message) {
    super(message);
    this.code = code;
  }

  public int code() {
    return code;
  }
}
