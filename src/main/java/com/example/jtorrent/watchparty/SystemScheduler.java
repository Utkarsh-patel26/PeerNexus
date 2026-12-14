package com.example.jtorrent.watchparty;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** The real thing: the system clock (or another one, to give a computer a clock of its own) and a timer thread. */
public final class SystemScheduler implements Scheduler, AutoCloseable {

  private final ScheduledExecutorService executor;
  private final LongSupplier clock;

  /** A scheduler on the system clock. */
  public SystemScheduler() {
    this(System::currentTimeMillis);
  }

  /**
   * A scheduler on another clock.
   *
   * @param clock the clock in milliseconds
   */
  public SystemScheduler(LongSupplier clock) {
    this.clock = clock;
    ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(1, task -> {
      Thread thread = new Thread(task, "watchparty-timer");
      thread.setDaemon(true);
      return thread;
    });
    pool.setRemoveOnCancelPolicy(true);
    this.executor = pool;
  }

  @Override
  public long nowMillis() {
    return clock.getAsLong();
  }

  @Override
  public Runnable at(long atMillis, Runnable task) {
    long delay = Math.max(0, atMillis - clock.getAsLong());
    ScheduledFuture<?> future = executor.schedule(task, delay, TimeUnit.MILLISECONDS);
    return () -> future.cancel(false);
  }

  @Override
  public Runnable every(long periodMillis, Runnable task) {
    ScheduledFuture<?> future = executor.scheduleWithFixedDelay(task, periodMillis, periodMillis,
        TimeUnit.MILLISECONDS);
    return () -> future.cancel(false);
  }

  @Override
  public void close() {
    executor.shutdownNow();
  }
}
