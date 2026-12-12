package com.example.jtorrent.relay;

import java.util.random.RandomGenerator;

/** Exponentially growing, jittered waits between reconnection attempts. */
public final class Backoff {

  private final long baseMillis;
  private final long maxMillis;
  private final RandomGenerator random;
  private int attempts;

  /**
   * Create a backoff.
   *
   * @param baseMillis the first ceiling
   * @param maxMillis the ceiling it never grows past
   * @param random the source of jitter
   */
  public Backoff(long baseMillis, long maxMillis, RandomGenerator random) {
    this.baseMillis = baseMillis;
    this.maxMillis = maxMillis;
    this.random = random;
  }

  /**
   * The wait before the next attempt: between half of the current ceiling and all of it.
   *
   * @return milliseconds
   */
  public synchronized long nextDelayMillis() {
    long ceiling = baseMillis;
    for (int i = 0; i < attempts && ceiling < maxMillis; i++) {
      ceiling = ceiling > maxMillis / 2 ? maxMillis : ceiling * 2;
    }
    ceiling = Math.min(ceiling, maxMillis);
    if (attempts < 62) {
      attempts++;
    }
    long half = ceiling - ceiling / 2;
    return ceiling / 2 + random.nextLong(half + 1);
  }

  /** Forget the failures, after a connection that worked. */
  public synchronized void reset() {
    attempts = 0;
  }
}
