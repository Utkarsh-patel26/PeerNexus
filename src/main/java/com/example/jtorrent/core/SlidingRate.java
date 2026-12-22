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
    // Interleaved (time, bytes) pairs. Keep at most one exhausted page for reuse.
    private static final int PAGE_LENGTH = 64;
    private final ArrayDeque<long[]> samples = new ArrayDeque<>();
    private long[] spare;
    private int first;
    private int end;
    private long totalBytes;
    private long lastTime = Long.MIN_VALUE;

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
        synchronized (samples) {
            advanceWindow();
            long[] tail = samples.peekLast();
            if (tail != null && tail[end - 2] == lastTime) {
                tail[end - 1] += bytes;
            } else {
                if (tail == null || end == PAGE_LENGTH) {
                    tail = spare == null ? new long[PAGE_LENGTH] : spare;
                    spare = null;
                    samples.addLast(tail);
                    end = 0;
                }
                tail[end++] = lastTime;
                tail[end++] = bytes;
            }
            totalBytes += bytes;
        }
    }

    /**
     * Bytes recorded inside the window.
     *
     * @return byte count
     */
    public long bytesInWindow() {
        synchronized (samples) {
            advanceWindow();
            return totalBytes;
        }
    }

    /**
     * Rate over the window.
     *
     * @return bytes per second
     */
    public long bytesPerSecond() {
        long bytes = bytesInWindow();
        if (windowMs % 1000 == 0) {
            return bytes / (windowMs / 1000);
        }
        return (long) (bytes * 1000.0 / windowMs);
    }

    private void advanceWindow() {
        // Sample inside the lock and preserve time order across wall-clock adjustments.
        lastTime = Math.max(lastTime, clock.getAsLong());
        if (lastTime < Long.MIN_VALUE + windowMs) {
            return;
        }
        long cutoff = lastTime - windowMs;
        long[] head;
        while ((head = samples.peekFirst()) != null && head[first] <= cutoff) {
            totalBytes -= head[first + 1];
            first += 2;
            if (first == PAGE_LENGTH || (head == samples.peekLast() && first == end)) {
                spare = samples.removeFirst();
                first = 0;
            }
        }
    }
}
