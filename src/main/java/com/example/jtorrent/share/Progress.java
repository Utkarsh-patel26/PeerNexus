package com.example.jtorrent.share;

import java.time.Duration;

/**
 * Hashing progress.
 *
 * @param done bytes hashed
 * @param total bytes to hash
 * @param etaMillis estimated milliseconds left, or -1 while it cannot be known yet
 */
public record Progress(long done, long total, long etaMillis) {

  /**
   * Progress after some time.
   *
   * @param done bytes hashed
   * @param total bytes to hash
   * @param elapsed time since the hashing began
   * @return the progress with its estimate
   */
  public static Progress at(long done, long total, Duration elapsed) {
    if (done <= 0) {
      return new Progress(done, total, -1);
    }
    if (done >= total) {
      return new Progress(done, total, 0);
    }
    return new Progress(done, total, elapsed.toMillis() * (total - done) / done);
  }
}
