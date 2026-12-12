package com.example.jtorrent.relay;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** At most {@code limit} events per key in any {@code windowMillis}; the clock is injected and memory is bounded. */
public final class RateLimiter {

  private static final int MAX_KEYS = 20_000;

  private final int limit;
  private final long windowMillis;
  private final LongSupplier millis;
  private final Map<String, ArrayDeque<Long>> events = new HashMap<>();

  /**
   * Make a limiter.
   *
   * @param limit events allowed per window; zero or less means no limit
   * @param windowMillis the window
   * @param millis the clock in milliseconds
   */
  public RateLimiter(int limit, long windowMillis, LongSupplier millis) {
    this.limit = limit;
    this.windowMillis = windowMillis;
    this.millis = millis;
  }

  /**
   * Count one event, if allowed.
   *
   * @param key who it is for (an IP address)
   * @return true if allowed, false if the key is over its limit (the event is not counted)
   */
  public synchronized boolean tryAcquire(String key) {
    if (limit <= 0) {
      return true;
    }
    long now = millis.getAsLong();
    if (events.size() >= MAX_KEYS && !events.containsKey(key)) {
      events.values().removeIf(queue -> queue.isEmpty() || now - queue.peekLast() >= windowMillis);
      if (events.size() >= MAX_KEYS) {
        return false;
      }
    }
    ArrayDeque<Long> queue = events.computeIfAbsent(key, k -> new ArrayDeque<>());
    while (!queue.isEmpty() && now - queue.peekFirst() >= windowMillis) {
      queue.pollFirst();
    }
    if (queue.size() >= limit) {
      return false;
    }
    queue.addLast(now);
    return true;
  }
}
