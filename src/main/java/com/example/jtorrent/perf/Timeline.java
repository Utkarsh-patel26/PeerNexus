package com.example.jtorrent.perf;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A record of what happened and when, for measuring how a download starts: trackers asked and answered, DHT lookups,
 * connection attempts, the first piece, disk writes. Off unless a benchmark switches it on, and then each mark costs one
 * queue insertion, so it is safe on the connect path.
 */
public final class Timeline {

  /** One thing that happened. */
  public record Mark(long millis, String kind, String detail, long value) {
  }

  private static final Timeline SHARED = new Timeline();

  private volatile boolean enabled;
  private volatile long startNanos = System.nanoTime();
  private final ConcurrentLinkedQueue<Mark> marks = new ConcurrentLinkedQueue<>();
  private final AtomicLong diskWrites = new AtomicLong();
  private final AtomicLong diskWriteNanos = new AtomicLong();
  private final AtomicLong diskWriteMaxNanos = new AtomicLong();
  private final AtomicLong diskLockWaitNanos = new AtomicLong();

  private Timeline() {
  }

  /**
   * The timeline the engine writes to.
   *
   * @return the shared timeline
   */
  public static Timeline shared() {
    return SHARED;
  }

  /** Start recording from now, forgetting what was recorded. */
  public void start() {
    marks.clear();
    diskWrites.set(0);
    diskWriteNanos.set(0);
    diskWriteMaxNanos.set(0);
    diskLockWaitNanos.set(0);
    startNanos = System.nanoTime();
    enabled = true;
  }

  /** Stop recording. */
  public void stop() {
    enabled = false;
  }

  /**
   * Whether anything is being recorded (callers skip building details when it is not).
   *
   * @return true while recording
   */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * Record that something happened now.
   *
   * @param kind a short name such as {@code tracker-reply} or {@code connect-ok}
   * @param detail what it concerned (an address, a tracker)
   * @param value a number that goes with it (peers returned, a delay), or 0
   */
  public void mark(String kind, String detail, long value) {
    if (enabled) {
      marks.add(new Mark((System.nanoTime() - startNanos) / 1_000_000, kind, detail, value));
    }
  }

  /**
   * Record one block written to disk.
   *
   * @param lockWaitNanos how long the writer waited for the file lock
   * @param writeNanos how long the write itself took
   */
  public void diskWrite(long lockWaitNanos, long writeNanos) {
    if (!enabled) {
      return;
    }
    diskWrites.incrementAndGet();
    diskWriteNanos.addAndGet(writeNanos);
    diskLockWaitNanos.addAndGet(lockWaitNanos);
    diskWriteMaxNanos.accumulateAndGet(writeNanos, Math::max);
  }

  /**
   * What was recorded, oldest first.
   *
   * @return a copy of the marks
   */
  public List<Mark> marks() {
    List<Mark> copy = new ArrayList<>(marks);
    copy.sort((a, b) -> Long.compare(a.millis(), b.millis()));
    return copy;
  }

  /**
   * How many marks of a kind were recorded.
   *
   * @param kind the kind
   * @return the count
   */
  public long count(String kind) {
    return marks.stream().filter(mark -> mark.kind().equals(kind)).count();
  }

  /**
   * Milliseconds from the start to the first mark of a kind.
   *
   * @param kind the kind
   * @return milliseconds, or -1 if there was none
   */
  public int distinctDetails(String kind) {
    return (int) marks().stream().filter(mark -> mark.kind().equals(kind)).map(Mark::detail).distinct().count();
  }

  public long firstAt(String kind) {
    return marks().stream().filter(mark -> mark.kind().equals(kind)).mapToLong(Mark::millis).findFirst().orElse(-1);
  }

  /**
   * A summary of the disk writes.
   *
   * @return count, mean and max write time, and total time spent waiting for the file lock, as text
   */
  public String diskSummary() {
    long count = diskWrites.get();
    double mean = count == 0 ? 0 : diskWriteNanos.get() / 1_000.0 / count;
    return String.format("writes=%d mean_us=%.1f max_us=%.1f lock_wait_ms=%d", count, mean,
        diskWriteMaxNanos.get() / 1_000.0, diskLockWaitNanos.get() / 1_000_000);
  }

  /**
   * Milliseconds since recording started.
   *
   * @return milliseconds
   */
  public long elapsedMillis() {
    return (System.nanoTime() - startNanos) / 1_000_000;
  }
}
