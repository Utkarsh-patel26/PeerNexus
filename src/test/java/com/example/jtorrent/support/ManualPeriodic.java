package com.example.jtorrent.support;

import com.example.jtorrent.core.PeriodicRunner;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Periodic runner that never fires by itself: tests call {@link #fire()} to run one round.
 */
public final class ManualPeriodic implements PeriodicRunner {

    private record Scheduled(long periodMillis, Runnable task) {
    }

    private final List<Scheduled> tasks = new CopyOnWriteArrayList<>();
    private volatile long lastPeriodMillis = -1;
    private final List<Long> periods = new CopyOnWriteArrayList<>();

    @Override
    public Runnable schedule(long periodMillis, Runnable task) {
        lastPeriodMillis = periodMillis;
        periods.add(periodMillis);
        Scheduled scheduled = new Scheduled(periodMillis, task);
        tasks.add(scheduled);
        return () -> tasks.remove(scheduled);
    }

    /** Run every scheduled task once, as if one period had elapsed. */
    public void fire() {
        for (Scheduled scheduled : tasks) {
            scheduled.task().run();
        }
    }

    /** Run one round of the timers with the given period. */
    public void fire(long periodMillis) {
        for (Scheduled scheduled : tasks) {
            if (scheduled.periodMillis() == periodMillis) {
                scheduled.task().run();
            }
        }
    }

    /** Every period a task was scheduled with, in order. */
    public List<Long> periods() {
        return periods;
    }

    public long lastPeriodMillis() {
        return lastPeriodMillis;
    }

    public int scheduledCount() {
        return tasks.size();
    }
}
