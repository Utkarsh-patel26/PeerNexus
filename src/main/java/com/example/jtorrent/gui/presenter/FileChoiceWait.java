package com.example.jtorrent.gui.presenter;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Waits for a received share's file list to be ready, without giving up because the session is slow to start. */
public final class FileChoiceWait {

  /** Sleeps between two looks at the session. */
  public interface Pause {
    void sleep(long millis) throws InterruptedException;
  }

  private static final long POLL_MILLIS = 100;

  private FileChoiceWait() {
  }

  /**
   * Wait until the session asks for a choice of files.
   *
   * @param awaiting whether the session is waiting for the choice
   * @param running whether the session is running
   * @param millis a monotonic clock in milliseconds
   * @param pause what to do between two looks
   * @param startGraceMillis how long a session may take to start running before it is taken for dead
   * @return true when the choice is wanted; false when the session never started or stopped before asking
   * @throws InterruptedException if the waiting thread is interrupted
   */
  public static boolean await(BooleanSupplier awaiting, BooleanSupplier running, LongSupplier millis, Pause pause,
      long startGraceMillis) throws InterruptedException {
    long begin = millis.getAsLong();
    boolean started = false;
    while (!awaiting.getAsBoolean()) {
      if (running.getAsBoolean()) {
        started = true;
      } else if (started || millis.getAsLong() - begin >= startGraceMillis) {
        return false;
      }
      pause.sleep(POLL_MILLIS);
    }
    return true;
  }
}
