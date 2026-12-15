package com.example.jtorrent.watchparty;

/** The clock of a watch party and the way it does things at a time; tests run it on a clock they move by hand. */
public interface Scheduler {

  /** @return this computer's clock in milliseconds (it need not agree with anyone else's) */
  long nowMillis();

  /**
   * Do something once, at a time on this computer's clock (at once if it has passed).
   *
   * @param atMillis the time
   * @param task what to do
   * @return cancels it
   */
  Runnable at(long atMillis, Runnable task);

  /**
   * Do something now and then.
   *
   * @param periodMillis the time between two runs
   * @param task what to do
   * @return cancels it
   */
  Runnable every(long periodMillis, Runnable task);
}
