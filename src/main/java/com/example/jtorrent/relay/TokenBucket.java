package com.example.jtorrent.relay;

import java.util.function.LongSupplier;

/** A token bucket: {@code ratePerSecond} tokens a second up to {@code burst}; thread-safe, clock injected. */
public final class TokenBucket {

  private final long ratePerSecond;
  private final long burst;
  private final LongSupplier nanos;
  private double tokens;
  private long last;

  /**
   * Make a bucket that starts full.
   *
   * @param ratePerSecond tokens added per second; zero or less means no limit
   * @param burst the most tokens the bucket holds
   * @param nanos a monotonic clock in nanoseconds
   */
  public TokenBucket(long ratePerSecond, long burst, LongSupplier nanos) {
    this.ratePerSecond = ratePerSecond;
    this.burst = Math.max(burst, 1);
    this.nanos = nanos;
    this.tokens = this.burst;
    this.last = nanos.getAsLong();
  }

  /**
   * Take tokens. When there are not enough, they are taken anyway (the bucket goes into debt) and the time to wait
   * until the debt is paid is returned, so a caller that waits that long keeps to the rate however large the request.
   *
   * @param count how many tokens (bytes)
   * @return nanoseconds to wait before using them, zero if none
   */
  public synchronized long take(long count) {
    if (ratePerSecond <= 0) {
      return 0;
    }
    long now = nanos.getAsLong();
    tokens = Math.min(burst, tokens + (now - last) * ratePerSecond / 1_000_000_000.0);
    last = now;
    tokens -= count;
    if (tokens >= 0) {
      return 0;
    }
    return (long) (-tokens * 1_000_000_000.0 / ratePerSecond);
  }
}
