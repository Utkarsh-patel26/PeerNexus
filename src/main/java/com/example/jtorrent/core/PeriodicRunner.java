package com.example.jtorrent.core;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Runs a task periodically. Production uses a real timer; tests inject one they fire by hand.
 */
@FunctionalInterface
public interface PeriodicRunner {

    /**
     * Schedule a task to run every {@code periodMillis}.
     *
     * @param periodMillis period in milliseconds
     * @param task         work to run
     * @return handle that cancels the schedule
     */
    Runnable schedule(long periodMillis, Runnable task);

    /**
     * Real-time runner backed by a daemon thread.
     *
     * @return runner
     */
    static PeriodicRunner system() {
        return (periodMillis, task) -> {
            ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "Choking-Algorithm");
                t.setDaemon(true);
                return t;
            });
            ScheduledFuture<?> future = executor.scheduleAtFixedRate(task, periodMillis, periodMillis,
                    TimeUnit.MILLISECONDS);
            return () -> {
                future.cancel(false);
                executor.shutdownNow();
            };
        };
    }
}
