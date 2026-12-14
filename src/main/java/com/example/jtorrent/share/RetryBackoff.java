package com.example.jtorrent.share;

import java.util.Random;

/**
 * How long to wait before the next try: a quick first retry, then doubling up to a ceiling, each wait spread by a
 * random fraction so that many nodes that failed together do not all try again together.
 */
public final class RetryBackoff {

  private final long firstMillis;
  private final long maxMillis;
  private final double jitter;
  private final Random random;
  private int failures;

  /**
   * Create a backoff.
   *
   * @param firstMillis the wait after the first failure
   * @param maxMillis the longest wait
   * @param jitter the fraction (0 to 1) by which a wait may differ from its nominal value, either way
   * @param random the source of the spread
   */
  public RetryBackoff(long firstMillis, long maxMillis, double jitter, Random random) {
    if (firstMillis <= 0 || maxMillis < firstMillis || jitter < 0 || jitter > 1) {
      throw new IllegalArgumentException("first and max must be positive (first <= max), jitter between 0 and 1");
    }
    this.firstMillis = firstMillis;
    this.maxMillis = maxMillis;
    this.jitter = jitter;
    this.random = random;
  }

  /** The backoff used between direct-connection attempts: 2 s, 4 s, 8 s ... up to a minute, spread by a quarter. */
  public static RetryBackoff forPunching() {
    return new RetryBackoff(2_000, 60_000, 0.25, new Random());
  }

  /** A constant wait without spread (tests, and callers that want a fixed pace). */
  public static RetryBackoff fixed(long millis) {
    return new RetryBackoff(millis, millis, 0, new Random());
  }

  /**
   * The wait before the next try, and count one more failure.
   *
   * @return milliseconds
   */
  public synchronized long nextMillis() {
    long nominal = firstMillis;
    for (int i = 0; i < failures && nominal < maxMillis; i++) {
      nominal = Math.min(maxMillis, nominal * 2);
    }
    failures++;
    double spread = jitter == 0 ? 0 : (random.nextDouble() * 2 - 1) * jitter;
    return Math.max(1, Math.round(nominal * (1 + spread)));
  }

  /** A try succeeded: the next failure starts from the short wait again. */
  public synchronized void reset() {
    failures = 0;
  }
}
