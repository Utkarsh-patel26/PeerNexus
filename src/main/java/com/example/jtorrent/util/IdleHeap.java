package com.example.jtorrent.util;

import java.util.function.LongSupplier;

/**
 * Gives the memory of a finished transfer back. A transfer fills the heap with short-lived objects and some of them are
 * promoted to the old generation before they die; a program that then does nothing makes no more garbage, so no collection
 * runs and the dead objects stay in the process (about 30 MB after a download in the desktop app's tray). One full
 * collection once the transfer has been quiet for a while frees them.
 */
public final class IdleHeap {

  /** How long nothing may have moved before the memory is collected. */
  public static final long QUIET_NANOS = 10_000_000_000L;

  private final LongSupplier nanos;
  private final Runnable collect;
  private long lastMoved;
  private boolean dirty;

  /**
   * Creates the helper.
   *
   * @param nanos the clock
   * @param collect what collects (a full garbage collection)
   */
  public IdleHeap(LongSupplier nanos, Runnable collect) {
    this.nanos = nanos;
    this.collect = collect;
  }

  /**
   * Tells that data moved.
   *
   * @param bytesPerSecond the rate that was just measured
   */
  public synchronized void rate(long bytesPerSecond) {
    if (bytesPerSecond > 0) {
      lastMoved = nanos.getAsLong();
      dirty = true;
    }
  }

  /**
   * Called every few seconds: collects once when data moved since the last collection and has not for {@link #QUIET_NANOS}.
   *
   * @return whether it collected
   */
  public synchronized boolean tick() {
    if (dirty && nanos.getAsLong() - lastMoved >= QUIET_NANOS) {
      dirty = false;
      collect.run();
      return true;
    }
    return false;
  }
}
