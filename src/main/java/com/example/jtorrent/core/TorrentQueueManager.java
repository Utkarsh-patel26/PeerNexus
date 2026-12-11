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

        void start();

        void stop();
    }

    private static final class Entry {
        final Queueable torrent;
        /** The user wants it running (it may be waiting for a slot). */
        boolean wanted;
        /** The queue has started it and has not stopped it since. */
        boolean started;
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
    private final Map<String, Entry> entries = new LinkedHashMap<>();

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
        return entry.started && (entry.torrent.isRunning() || now - entry.startedAt < STARTUP_GRACE_MS);
    }

    /** Apply the limits: forget torrents that ended, stop the excess, start waiting ones in priority order. */
    public synchronized void process() {
        long now = clock.getAsLong();
        for (Entry entry : entries.values()) {
            if (entry.started && !isActive(entry, now)) {
                entry.started = false;
                entry.wanted = false; // it ended on its own (finished without seeding, or failed)
            }
        }
        enforceLimits(now);
        for (Map.Entry<String, Entry> item : entries.entrySet()) {
            Entry entry = item.getValue();
            if (!entry.wanted || isActive(entry, now)) {
                continue;
            }
            boolean seed = entry.torrent.isComplete();
            if (!hasRoomFor(seed, now)) {
                continue;
            }
            logger.info("Starting %s from the queue", item.getKey());
            entry.torrent.start();
            entry.started = true;
            entry.startedAt = now;
        }
    }

    private void enforceLimits(long now) {
        List<Map.Entry<String, Entry>> lowestFirst = new ArrayList<>(entries.entrySet());
        java.util.Collections.reverse(lowestFirst);
        stopWhile(lowestFirst, now, true, maxDownloads.getAsInt());
        stopWhile(lowestFirst, now, false, maxSeeds.getAsInt());
        stopWhile(lowestFirst, now, null, maxTotal.getAsInt());
    }

    /** Stop the lowest-priority active torrents of a kind (null = any) while there are more than {@code limit}. */
    private void stopWhile(List<Map.Entry<String, Entry>> lowestFirst, long now, Boolean downloads, int limit) {
        if (limit <= 0) {
            return;
        }
        for (Map.Entry<String, Entry> item : lowestFirst) {
            if (count(now, downloads) <= limit) {
                return;
            }
            Entry entry = item.getValue();
            if (isActive(entry, now) && (downloads == null || downloads != entry.torrent.isComplete())) {
                logger.info("Stopping %s: over the active torrent limit", item.getKey());
                entry.torrent.stop();
                entry.started = false;
            }
        }
    }

    private int count(long now, Boolean downloads) {
        int count = 0;
        for (Entry entry : entries.values()) {
            if (isActive(entry, now) && (downloads == null || downloads != entry.torrent.isComplete())) {
                count++;
            }
        }
        return count;
    }

    private boolean hasRoomFor(boolean seed, long now) {
        int limit = seed ? maxSeeds.getAsInt() : maxDownloads.getAsInt();
        if (limit > 0 && count(now, !seed) >= limit) {
            return false;
        }
        int total = maxTotal.getAsInt();
        return total <= 0 || count(now, null) < total;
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
