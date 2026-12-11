package com.example.jtorrent.web;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.events.DhtStatsEvent;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.TransferStatsEvent;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.logging.PerformanceMetrics;
import java.util.Collection;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Once per second publishes a {@code TransferStatsEvent} for every running torrent and, when any session has a DHT
 * node, one {@code DhtStatsEvent} with the totals and the number of DHT queries sent since the last tick.
 */
public final class TransferStatsTicker {

    private static final Logger LOGGER = Logger.getLogger(TransferStatsTicker.class);

    private final Supplier<Collection<TorrentSession>> sessions;
    private final ScheduledExecutorService scheduler;
    private ScheduledFuture<?> task;
    private long lastDhtQueries = PerformanceMetrics.shared().getCounter(PerformanceMetrics.DHT_QUERIES);

    public TransferStatsTicker(Supplier<Collection<TorrentSession>> sessions,
            ScheduledExecutorService scheduler) {
        this.sessions = sessions;
        this.scheduler = scheduler;
    }

    /**
     * Whether the ticker has been started and not stopped.
     *
     * @return true while publishing
     */
    public synchronized boolean isRunning() {
        return task != null;
    }

    /** Start publishing every second. */
    public synchronized void start() {
        if (task == null) {
            task = scheduler.scheduleAtFixedRate(this::tickSafely, 1, 1, TimeUnit.SECONDS);
        }
    }

    /** Publish one event per running torrent right now. */
    public void tick() {
        publishDhtStats();
        for (TorrentSession session : sessions.get()) {
            if (!session.isRunning() || session.getTorrentFile() == null
                    || session.getDownloadState() == null) {
                continue;
            }
            long total = session.getTorrentFile().totalLength();
            long downloaded = session.getDownloadState().getDownloadedBytes();
            double progress = total > 0 ? (double) downloaded / total : 0.0;
            EventBus.getInstance().publish(new TransferStatsEvent(
                    session.getTorrentFile().infoHash(),
                    session.getDownloadRateBytesPerSec(),
                    session.getUploadRateBytesPerSec(),
                    downloaded,
                    session.getTotalUploadedBytes(),
                    session.getConnectedPeerCount(),
                    progress));
        }
    }

    private void publishDhtStats() {
        int nodes = 0;
        int peers = 0;
        boolean any = false;
        for (TorrentSession session : sessions.get()) {
            com.example.jtorrent.dht.DhtNode.Stats stats = session.getDhtStats();
            if (stats != null) {
                any = true;
                nodes += stats.nodes();
                peers += stats.peers();
            }
        }
        long queries = PerformanceMetrics.shared().getCounter(PerformanceMetrics.DHT_QUERIES);
        long sent = queries - lastDhtQueries;
        lastDhtQueries = queries;
        if (any) {
            EventBus.getInstance().publish(new DhtStatsEvent(nodes, (int) sent, peers));
        }
    }

    private void tickSafely() {
        try {
            tick();
        } catch (RuntimeException e) {
            // a failing tick must not cancel the schedule
            LOGGER.warn("Stats tick failed: %s", e.getMessage());
        }
    }

    /** Stop publishing. */
    public synchronized void stop() {
        if (task != null) {
            task.cancel(false);
            task = null;
        }
    }
}
