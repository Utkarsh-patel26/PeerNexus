package com.example.jtorrent.core;

import com.example.jtorrent.logging.Logger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * Decides which torrents run. At most {@code maxDownloads} unfinished torrents, {@code maxSeeds} finished ones and
 * {@code maxTotal} in all are active at once (0 means no limit); the others wait in priority order, which the user can
 * change. A torrent that is waiting is "queued"; one the user stopped is not queued and never started by the queue.
 * Running torrents are never preempted by reordering; they are only stopped when a limit is lowered.
 */
public class TorrentQueueManager {

    private static final Logger logger = Logger.getLogger(TorrentQueueManager.class);

    /** How long a started torrent counts as active before it has to be seen running. */
    private static final long STARTUP_GRACE_MS = 15_000;

    /** A torrent the queue can start and stop. */
    public interface Queueable {
        boolean isRunning();

        boolean isComplete();

        default boolean hasFailed() {
            return false;
        }

        void start();

        void stop();
    }

    private static final class Entry {
        final Queueable torrent;
        /** The user wants it running (it may be waiting for a slot). */
        boolean wanted;
        /** The queue has started it and has not stopped it since. */
        boolean started;
        // A completion transition during a tick is accounted for on the next tick.
        boolean seed;
        long startedAt;

        Entry(Queueable torrent) {
            this.torrent = torrent;
        }
    }

    private final IntSupplier maxDownloads;
    private final IntSupplier maxSeeds;
    private final IntSupplier maxTotal;
    private final LongSupplier clock;
    /** In priority order, first is highest. */
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    /**
     * Create a queue.
     *
     * @param maxDownloads active unfinished torrents allowed (0 = unlimited), read at every decision
     * @param maxSeeds active finished torrents allowed (0 = unlimited)
     * @param maxTotal active torrents allowed in all (0 = unlimited)
     * @param clock millisecond time source
     */
    public TorrentQueueManager(IntSupplier maxDownloads, IntSupplier maxSeeds, IntSupplier maxTotal, LongSupplier clock) {
        this.maxDownloads = maxDownloads;
        this.maxSeeds = maxSeeds;
        this.maxTotal = maxTotal;
        this.clock = clock;
    }

    /**
     * Put a torrent at the bottom of the queue. It does not run until {@link #request} is called.
     *
     * @param hash its id
     * @param torrent how to start and stop it
     */
    public synchronized void add(String hash, Queueable torrent) {
        entries.putIfAbsent(hash, new Entry(torrent));
    }

    /**
     * Take a torrent out of the queue, stopping it if it runs.
     *
     * @param hash its id
     */
    public void remove(String hash) {
        synchronized (this) {
            Entry entry = entries.remove(hash);
            if (entry != null && (entry.started || entry.torrent.isRunning())) {
                entry.torrent.stop();
            }
        }
        process();
    }

    /**
     * The user wants the torrent running: it starts now or waits for a free slot.
     *
     * @param hash its id
     */
    public void request(String hash) {
        synchronized (this) {
            Entry entry = entries.get(hash);
            if (entry == null) {
                return;
            }
            if (!entry.torrent.isRunning() && entry.torrent.hasFailed()) {
                entry.started = false;
            }
            entry.wanted = true;
        }
        process();
    }

    /**
     * The user stopped the torrent: it stops now and is left alone.
     *
     * @param hash its id
     */
    public void release(String hash) {
        synchronized (this) {
            Entry entry = entries.get(hash);
            if (entry == null) {
                return;
            }
            entry.wanted = false;
            if (entry.started || entry.torrent.isRunning()) {
                entry.torrent.stop();
            }
            entry.started = false;
        }
        process();
    }

    private boolean isActive(Entry entry, long now) {
        return entry.started && (entry.torrent.isRunning()
                || (!entry.torrent.hasFailed() && now - entry.startedAt < STARTUP_GRACE_MS));
    }

    /** Withdraw every request before stopping any torrent, so no waiting download inherits a slot. */
    synchronized int releaseAll() {
        int released = 0;
        for (Entry entry : entries.values()) {
            if (entry.wanted || entry.torrent.isRunning()) {
                released++;
            }
            entry.wanted = false;
        }
        for (Entry entry : entries.values()) {
            if (entry.started || entry.torrent.isRunning()) {
                entry.started = false;
                entry.torrent.stop();
            }
        }
        return released;
    }

    /** A delayed start may have lost its slot, or the same hash may now name another registration. */
    synchronized boolean hasSlot(String hash, Queueable torrent) {
        Entry entry = entries.get(hash);
        return entry != null && entry.torrent == torrent && entry.wanted && entry.started;
    }

    /** Apply one snapshot of the limits and active counts, including starts still in their grace period. */
    public synchronized void process() {
        long now = clock.getAsLong();
        int downloadLimit = maxDownloads.getAsInt();
        int seedLimit = maxSeeds.getAsInt();
        int totalLimit = maxTotal.getAsInt();
        int downloads = 0;
        int seeds = 0;
        for (Entry entry : entries.values()) {
            if (!entry.started) {
                continue;
            }
            if (!isActive(entry, now)) {
                entry.started = false;
                entry.wanted = false;
            } else {
                entry.seed = entry.torrent.isComplete();
                if (entry.seed) {
                    seeds++;
                } else {
                    downloads++;
                }
            }
        }
        // Apply the class limits before the combined limit. Otherwise we might stop an extra torrent.
        downloads = trim(downloads, downloadLimit, false);
        seeds = trim(seeds, seedLimit, true);
        if (trim(downloads + seeds, totalLimit, null) < downloads + seeds) {
            return; // all remaining slots are occupied
        }
        for (var item : entries.entrySet()) {
            if (overLimit(downloads + seeds + 1, totalLimit)) {
                break;
            }
            Entry entry = item.getValue();
            if (!entry.wanted || entry.started) {
                continue;
            }
            boolean seed = entry.torrent.isComplete();
            if (seed ? overLimit(seeds + 1, seedLimit) : overLimit(downloads + 1, downloadLimit)) {
                continue;
            }
            logger.info("Starting %s from the queue", item.getKey());
            entry.torrent.start();
            entry.started = true;
            entry.startedAt = now;
            if (seed) {
                seeds++;
            } else {
                downloads++;
            }
        }
    }

    private static boolean overLimit(int active, int limit) {
        return limit > 0 && active > limit;
    }

    /** Give up lowest-priority slots first. A null class includes both seeds and downloads. */
    private int trim(int active, int limit, Boolean seed) {
        if (overLimit(active, limit)) {
            for (var item : entries.reversed().entrySet()) {
                Entry entry = item.getValue();
                if (entry.started && (seed == null || seed == entry.seed)) {
                    logger.info("Stopping %s: over the active torrent limit", item.getKey());
                    entry.torrent.stop();
                    entry.started = false;
                    if (--active == limit) {
                        break;
                    }
                }
            }
        }
        return active;
    }

    synchronized void shutdown() {
        releaseAll();
        entries.clear();
    }

    /**
     * Whether the user still wants the torrent running (it was requested and not released or removed).
     *
     * @param hash its id
     * @return true if wanted
     */
    public synchronized boolean isWanted(String hash) {
        Entry entry = entries.get(hash);
        return entry != null && entry.wanted;
    }

    /**
     * Whether the torrent is waiting for a free slot.
     *
     * @param hash its id
     * @return true if the user wants it running but the queue has not started it
     */
    public synchronized boolean isQueued(String hash) {
        Entry entry = entries.get(hash);
        return entry != null && entry.wanted && !isActive(entry, clock.getAsLong());
    }

    /**
     * The torrents in priority order.
     *
     * @return ids, highest priority first
     */
    public synchronized List<String> order() {
        return new ArrayList<>(entries.keySet());
    }

    private void reorder(String hash, java.util.function.Consumer<List<String>> change) {
        synchronized (this) {
            if (!entries.containsKey(hash)) {
                return;
            }
            List<String> keys = new ArrayList<>(entries.keySet());
            change.accept(keys);
            Map<String, Entry> reordered = new LinkedHashMap<>();
            keys.forEach(key -> reordered.put(key, entries.get(key)));
            entries.clear();
            entries.putAll(reordered);
        }
        process();
    }

    /**
     * Give a torrent the highest priority.
     *
     * @param hash its id
     */
    public void moveToTop(String hash) {
        reorder(hash, keys -> {
            keys.remove(hash);
            keys.add(0, hash);
        });
    }

    /**
     * Give a torrent the lowest priority.
     *
     * @param hash its id
     */
    public void moveToBottom(String hash) {
        reorder(hash, keys -> {
            keys.remove(hash);
            keys.add(hash);
        });
    }

    /**
     * Raise a torrent's priority by one place.
     *
     * @param hash its id
     */
    public void moveUp(String hash) {
        reorder(hash, keys -> {
            int index = keys.indexOf(hash);
            if (index > 0) {
                java.util.Collections.swap(keys, index, index - 1);
            }
        });
    }

    /**
     * Lower a torrent's priority by one place.
     *
     * @param hash its id
     */
    public void moveDown(String hash) {
        reorder(hash, keys -> {
            int index = keys.indexOf(hash);
            if (index >= 0 && index < keys.size() - 1) {
                java.util.Collections.swap(keys, index, index + 1);
            }
        });
    }
}
