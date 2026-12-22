package com.example.jtorrent.storage;

import java.util.LinkedHashMap;

/** Byte-bounded LRU disk cache for optional in-memory piece reads. */
public class DiskCache {

    private final long maxSizeBytes;
    // A lookup changes access order, so readers and writers share the same lock.
    private final LinkedHashMap<Integer, byte[]> cache = new LinkedHashMap<>(16, 0.75f, true);
    private long cacheHits;
    private long cacheMisses;
    private long currentSizeBytes;

    public DiskCache(int maxSizeMB) {
        this.maxSizeBytes = (long) Math.max(0, maxSizeMB) * 1024 * 1024;
    }

    public synchronized byte[] get(int pieceIndex) {
        byte[] data = cache.get(pieceIndex);
        if (data == null) {
            cacheMisses++;
            return null;
        }
        cacheHits++;
        return data.clone();
    }

    public synchronized void put(int pieceIndex, byte[] data) {
        if (data == null) {
            return;
        }
        remove(pieceIndex);
        if (data.length == 0 || data.length > maxSizeBytes) {
            return;
        }
        var entries = cache.values().iterator();
        while (currentSizeBytes > maxSizeBytes - data.length) {
            currentSizeBytes -= entries.next().length;
            entries.remove();
        }
        cache.put(pieceIndex, data.clone());
        currentSizeBytes += data.length;
    }

    /** Remove piece data from cache. */
    public synchronized void remove(int pieceIndex) {
        byte[] removed = cache.remove(pieceIndex);
        if (removed != null) {
            currentSizeBytes -= removed.length;
        }
    }

    /** Clear all cached data. */
    public synchronized void clear() {
        cache.clear();
        currentSizeBytes = 0;
    }

    public synchronized double getHitRate() {
        long total = cacheHits + cacheMisses;
        return total == 0 ? 0.0 : (double) cacheHits / total;
    }

    public synchronized String getStatistics() {
        double usedPercent = maxSizeBytes == 0 ? 0 : 100.0 * currentSizeBytes / maxSizeBytes;
        return String.format(
                "Cache: %.2f MB / %.2f MB (%.1f%% full), Hits: %d, Misses: %d, Hit Rate: %.1f%%",
                currentSizeBytes / (1024.0 * 1024.0), maxSizeBytes / (1024.0 * 1024.0), usedPercent,
                cacheHits, cacheMisses, getHitRate() * 100);
    }
}
