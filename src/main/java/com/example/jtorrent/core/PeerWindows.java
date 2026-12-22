package com.example.jtorrent.core;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * How many block requests to keep in flight to each peer. A peer that is fast and far away needs many requests in
 * flight to stay busy (its bandwidth-delay product); a slow or near one needs few, and more only delay the blocks.
 * A new peer starts at a modest window that doubles each round trip while the peer keeps up (slow start), then follows
 * the peer's measured rate and round-trip time. A request that times out halves the window.
 *
 * <p>Thread-safe; the clock is injected so the behaviour can be tested without waiting.
 */
final class PeerWindows {

    /** Bytes in one block request. */
    static final int BLOCK = 16384;
    /** Fewest requests ever kept in flight to a peer that is allowed any. */
    static final int FLOOR = 4;
    /** Most requests ever kept in flight to one peer, whatever it says it can queue. */
    static final int CEILING = 500;
    /** What a peer is assumed to accept when it does not say (the value BEP 10 clients commonly send). */
    static final int DEFAULT_PEER_QUEUE = 250;

    private static final double RATE_SAMPLE_NANOS = 250e6;
    private static final double HEADROOM = 2.0;
    private static final long MIN_RTT_AGE_NANOS = 10_000_000_000L;

    private final IntSupplier initialWindow;
    private final LongSupplier nanos;
    private final LongSupplier maxTimeoutMillis;
    private final Map<InetSocketAddress, Window> windows = new ConcurrentHashMap<>();

    /**
     * Create windows that start at {@code initialWindow} requests.
     *
     * @param initialWindow requests a new peer starts with (the "request queue size" setting)
     * @param nanos monotonic clock
     * @param maxTimeoutMillis supplies the longest a request may be outstanding before it counts as lost
     */
    PeerWindows(IntSupplier initialWindow, LongSupplier nanos, LongSupplier maxTimeoutMillis) {
        this.initialWindow = initialWindow;
        this.nanos = nanos;
        this.maxTimeoutMillis = maxTimeoutMillis;
    }

    private static final class Window {
        int size;
        int cap = DEFAULT_PEER_QUEUE;
        boolean slowStart = true;
        double srttMillis = -1;
        double minRttMillis = -1; // the round trip without queueing: what the bandwidth-delay product is made of
        long minRttAt;
        double rate; // bytes per second, smoothed
        long sampleStart;
        long sampleBytes;
        int roundBlocks;
        double roundStartRate;

        Window(int size) {
            this.size = size;
        }
    }

    private Window window(InetSocketAddress peer) {
        return windows.computeIfAbsent(peer,
                p -> new Window(Math.max(1, Math.min(initialWindow.getAsInt(), DEFAULT_PEER_QUEUE))));
    }

    /**
     * Requests to keep in flight to a peer now.
     *
     * @param peer the peer
     * @return the window, at least 1
     */
    int sizeFor(InetSocketAddress peer) {
        Window w = window(peer);
        synchronized (w) {
            return Math.max(1, Math.min(w.size, w.cap));
        }
    }

    /**
     * Record how many requests the peer says it queues at most (the {@code reqq} of its extension handshake).
     *
     * @param peer the peer
     * @param reqq what it said; non-positive values are ignored
     */
    void setPeerQueueLimit(InetSocketAddress peer, int reqq) {
        if (reqq <= 0) {
            return;
        }
        Window w = window(peer);
        synchronized (w) {
            w.cap = Math.min(reqq, CEILING);
            w.size = Math.min(w.size, w.cap);
        }
    }

    /**
     * A block arrived.
     *
     * @param peer who sent it
     * @param bytes block size
     * @param roundTripMillis time from the request to the block
     */
    void onBlock(InetSocketAddress peer, int bytes, long roundTripMillis) {
        Window w = window(peer);
        synchronized (w) {
            double rtt = Math.max(1, roundTripMillis);
            long now = nanos.getAsLong();
            if (w.srttMillis < 0) {
                // nanoTime has an arbitrary origin and can be negative.
                w.sampleStart = now;
            }
            w.srttMillis = w.srttMillis < 0 ? rtt : 0.875 * w.srttMillis + 0.125 * rtt;
            if (w.minRttMillis < 0 || rtt < w.minRttMillis || now - w.minRttAt > MIN_RTT_AGE_NANOS) {
                w.minRttMillis = rtt;
                w.minRttAt = now;
            }
            w.sampleBytes += bytes;
            double elapsed = now - w.sampleStart;
            if (elapsed >= RATE_SAMPLE_NANOS) {
                double sample = w.sampleBytes / (elapsed / 1e9);
                w.rate = w.rate == 0 ? sample : 0.6 * w.rate + 0.4 * sample;
                w.sampleStart = now;
                w.sampleBytes = 0;
            }
            if (w.slowStart) {
                w.roundBlocks++;
                if (w.roundBlocks >= w.size && w.rate > 0) {
                    w.roundBlocks = 0;
                    // a whole window came back: ask for more as long as the peer's rate still grew with the last round
                    if (w.roundStartRate == 0 || w.rate >= 1.1 * w.roundStartRate) {
                        w.size = Math.min(w.size * 2, w.cap);
                        w.roundStartRate = w.rate;
                    } else {
                        w.slowStart = false;
                    }
                }
            } else if (w.rate > 0) {
                // the round trip WITHOUT queueing: with the smoothed one, the delay our own requests cause would raise
                // the window, which would raise the delay, until the peer's limit
                int target = (int) (Math.ceil(w.rate * (w.minRttMillis / 1000.0) / BLOCK * HEADROOM) + 2);
                w.size = Math.min(w.cap, Math.max(FLOOR, Math.min(target, w.size * 2)));
            }
        }
    }

    /**
     * A request to the peer went unanswered for too long: ask for less.
     *
     * @param peer the peer
     */
    void onTimeout(InetSocketAddress peer) {
        Window w = window(peer);
        synchronized (w) {
            w.slowStart = false;
            w.size = Math.min(w.size, Math.max(FLOOR, w.size / 2));
        }
    }

    /**
     * How long a request to this peer may stay unanswered before it is given up: a few round trips (which include the
     * time the peer takes to get to it), never beyond the configured limit.
     *
     * @param peer the peer
     * @return milliseconds
     */
    long timeoutMillisFor(InetSocketAddress peer) {
        Window w = windows.get(peer);
        long max = maxTimeoutMillis.getAsLong();
        if (w == null) {
            return max;
        }
        synchronized (w) {
            if (w.srttMillis < 0) {
                return max;
            }
            return Math.min(max, Math.max(3000, (long) (4 * w.srttMillis) + 1000));
        }
    }

    /**
     * Forget a peer that disconnected.
     *
     * @param peer the peer
     */
    void forget(InetSocketAddress peer) {
        windows.remove(peer);
    }
}
