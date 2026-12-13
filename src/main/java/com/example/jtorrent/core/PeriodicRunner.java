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
                Thread t = new Thread(r, "Periodic-Task");
                t.setDaemon(true);
                return t;
            });
            // a run that throws would otherwise cancel every later run without a word
            Runnable guarded = () -> {
                try {
                    task.run();
                } catch (Throwable failure) {
                    com.example.jtorrent.logging.Logger.getLogger(PeriodicRunner.class)
                            .error("A periodic task failed (it runs again on schedule): %s", failure,
                                    failure.toString());
                    if (failure instanceof VirtualMachineError fatal) {
                        throw fatal;
                    }
                }
            };
            ScheduledFuture<?> future = executor.scheduleAtFixedRate(guarded, periodMillis, periodMillis,
                    TimeUnit.MILLISECONDS);
            return () -> {
                future.cancel(false);
                executor.shutdownNow();
            };
        };
    }
}
