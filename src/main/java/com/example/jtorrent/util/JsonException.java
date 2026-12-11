package com.example.jtorrent.util;

/** Malformed JSON, or a value that cannot be written as JSON. The message says where. */
public class JsonException extends IllegalArgumentException {

  private static final long serialVersionUID = 1L;

  public JsonException(String message) {
    super(message);
  }
}
