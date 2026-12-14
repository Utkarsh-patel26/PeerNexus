package com.example.jtorrent.share;

import java.util.function.BooleanSupplier;

/** Tries to open a direct connection again and again, waiting longer after each failure, until it is not needed. */
public final class PunchRetry {

  /** One try. */
  public interface Attempt {
    /**
     * Try once.
     *
     * @return true when a direct connection was opened
     * @throws InterruptedException if interrupted
     */
    boolean tryOnce() throws InterruptedException;
  }

  /** Waiting; replaced in tests so that no real time passes. */
  public interface Pause {
    /**
     * Wait.
     *
     * @param millis how long
     * @throws InterruptedException if interrupted
     */
    void sleep(long millis) throws InterruptedException;
  }

  private PunchRetry() {
  }

  /**
   * Run the tries.
   *
   * @param needed true while a direct connection is still wanted
   * @param attempt one try
   * @param backoff the waits between failed tries
   * @param pause how to wait
   * @throws InterruptedException if interrupted
   */
  public static void run(BooleanSupplier needed, Attempt attempt, RetryBackoff backoff, Pause pause)
      throws InterruptedException {
    while (needed.getAsBoolean()) {
      if (attempt.tryOnce()) {
        backoff.reset();
        continue;
      }
      pause.sleep(backoff.nextMillis());
    }
  }
}
