package com.example.jtorrent.share;

import java.time.Instant;

/**
 * When a share stops by itself.
 *
 * @param expiresAt the moment it stops being served, or null
 * @param maxCopies how many recipients may finish before it stops, 0 for no limit
 */
public record ShareTerms(Instant expiresAt, int maxCopies) {

  public static final ShareTerms NONE = new ShareTerms(null, 0);

  /**
   * Check the values.
   *
   * @param expiresAt the moment it stops being served, or null
   * @param maxCopies how many recipients may finish before it stops, 0 for no limit
   */
  public ShareTerms {
    if (maxCopies < 0) {
      throw new IllegalArgumentException("The number of copies cannot be negative");
    }
  }
}
