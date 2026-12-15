package com.example.jtorrent.watchparty;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

/**
 * How far a member's clock is from the host's, worked out the way NTP does: each exchange of a ping and a pong gives the
 * time the member sent it (t0), the host got it (t1), the host answered (t2) and the member got the answer (t3). The
 * offset is {@code ((t1 - t0) + (t2 - t3)) / 2} and is wrong by at most half the difference between the two ways'
 * delays, so the exchanges that took the shortest are the ones to trust. Several are kept; the offset is the median of
 * the best half, which a single slow answer cannot move.
 */
public final class ClockSync {

  /** How many exchanges are kept. */
  public static final int CAPACITY = 16;
  /** How many exchanges it takes before the offset is used. */
  public static final int MINIMUM = 3;

  private record Sample(long offset, long roundTrip) {
  }

  private final Deque<Sample> samples = new ArrayDeque<>();

  /**
   * Add one exchange.
   *
   * @param t0 the member's clock when it sent the ping
   * @param t1 the host's clock when it got it
   * @param t2 the host's clock when it answered
   * @param t3 the member's clock when it got the answer
   */
  public synchronized void add(long t0, long t1, long t2, long t3) {
    long roundTrip = (t3 - t0) - (t2 - t1);
    if (roundTrip < 0 || t3 < t0 || t2 < t1) {
      return; // a clock that went backwards in the middle of an exchange: the exchange tells nothing
    }
    samples.addLast(new Sample(((t1 - t0) + (t2 - t3)) / 2, roundTrip));
    while (samples.size() > CAPACITY) {
      samples.removeFirst();
    }
  }

  /** @return true once enough exchanges are in for {@link #offsetMillis()} to mean something */
  public synchronized boolean isReady() {
    return samples.size() >= MINIMUM;
  }

  /** @return how many exchanges are kept */
  public synchronized int size() {
    return samples.size();
  }

  /**
   * The host's clock minus the member's: add it to the member's clock to get the host's.
   *
   * @return milliseconds, zero until the first exchange
   */
  public synchronized long offsetMillis() {
    if (samples.isEmpty()) {
      return 0;
    }
    List<Sample> byDelay = new ArrayList<>(samples);
    byDelay.sort(Comparator.comparingLong(Sample::roundTrip));
    int keep = Math.max(1, (byDelay.size() + 1) / 2);
    List<Long> offsets = new ArrayList<>();
    for (int i = 0; i < keep; i++) {
      offsets.add(byDelay.get(i).offset());
    }
    offsets.sort(Long::compare);
    return offsets.get(offsets.size() / 2);
  }

  /**
   * The shortest round trip kept.
   *
   * @return milliseconds, or -1 without exchanges
   */
  public synchronized long bestRoundTripMillis() {
    return samples.stream().mapToLong(Sample::roundTrip).min().orElse(-1);
  }

  /** Forget everything (the host changed, so the clock to follow is another). */
  public synchronized void reset() {
    samples.clear();
  }
}
