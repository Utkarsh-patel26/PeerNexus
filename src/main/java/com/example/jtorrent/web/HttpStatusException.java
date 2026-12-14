package com.example.jtorrent.web;

/** A request that is refused with a status other than 200 (for example 403 for a path outside the shared roots). */
public final class HttpStatusException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final int status;

  /**
   * Create the exception.
   *
   * @param status the HTTP status to answer with
   * @param message what to tell the caller
   */
  public HttpStatusException(int status, String message) {
    super(message);
    this.status = status;
  }

  public int status() {
    return status;
  }
}
