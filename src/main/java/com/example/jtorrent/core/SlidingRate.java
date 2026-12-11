package com.example.jtorrent.core;

import java.util.ArrayDeque;
import java.util.function.LongSupplier;

/**
 * Byte rate over a sliding time window, driven by an injectable millisecond clock.
 *
 * <p>The rate is the number of bytes recorded inside the window divided by the window length in
 * seconds, so an idle source is exactly zero once the window has passed.
 */
public final class SlidingRate {

    private final LongSupplier clock;
    private final long windowMs;
    /** Samples as {timestampMillis, bytes}, oldest first. */
    private final ArrayDeque<long[]> samples = new ArrayDeque<>();

    /**
     * Create a rate meter.
     *
     * @param clock    millisecond time source
     * @param windowMs window length in milliseconds (at least 1000)
     */
    public SlidingRate(LongSupplier clock, long windowMs) {
        if (windowMs < 1000) {
            throw new IllegalArgumentException("windowMs must be at least 1000, was " + windowMs);
        }
        this.clock = clock;
        this.windowMs = windowMs;
    }

    /**
     * Record bytes transferred now.
     *
     * @param bytes byte count
     */
    public void record(long bytes) {
        long now = clock.getAsLong();
        synchronized (samples) {
            samples.addLast(new long[] {now, bytes});
            prune(now - windowMs);
        }
    }

    /**
     * Bytes recorded inside the window.
     *
     * @return byte count
     */
    public long bytesInWindow() {
        long cutoff = clock.getAsLong() - windowMs;
        long total = 0;
        synchronized (samples) {
            prune(cutoff);
            for (long[] sample : samples) {
                total += sample[1];
            }
        }
        return total;
    }

    /**
     * Rate over the window.
     *
     * @return bytes per second
     */
    public long bytesPerSecond() {
        return bytesInWindow() / (windowMs / 1000);
    }

    private void prune(long cutoff) {
        while (!samples.isEmpty() && samples.peekFirst()[0] <= cutoff) {
            samples.pollFirst();
        }
    }
}
