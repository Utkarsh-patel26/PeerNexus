package com.example.jtorrent.core;

import com.example.jtorrent.logging.Logger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Aggregates transfer statistics and provides periodic summary logging
 * to reduce log spam from individual block transfers.
 */
public class TransferStats {

    private final Logger logger;
    private final String context;

    // Download stats
    private final AtomicLong downloadedBlocks = new AtomicLong(0);
    private final AtomicLong downloadedBytes = new AtomicLong(0);
    private final AtomicLong downloadRequests = new AtomicLong(0);

    // Upload stats
    private final AtomicLong uploadedBlocks = new AtomicLong(0);
    private final AtomicLong uploadedBytes = new AtomicLong(0);
    private final AtomicLong uploadRequests = new AtomicLong(0);

    // Peer stats
    private final AtomicLong peersConnected = new AtomicLong(0);
    private final AtomicLong peersUnchoked = new AtomicLong(0);
    private final AtomicLong peersFailed = new AtomicLong(0);

    // Piece stats
    private final AtomicLong piecesCompleted = new AtomicLong(0);
    private final AtomicLong piecesInProgress = new AtomicLong(0);

    private final java.util.function.LongSupplier clock;
    private long lastLogTime;
    /** Upload samples as {timestampMillis, bytes}, oldest first. */
    private final java.util.ArrayDeque<long[]> uploadSamples = new java.util.ArrayDeque<>();
    private long lastDownloadBytes = 0;
    private long lastUploadBytes = 0;

    public TransferStats(Logger logger, String context) {
        this(logger, context, System::currentTimeMillis);
    }

    /**
     * Create stats with an injectable millisecond clock.
     *
     * @param logger  logger
     * @param context log context label
     * @param clock   millisecond time source
     */
    public TransferStats(Logger logger, String context, java.util.function.LongSupplier clock) {
        this.logger = logger;
        this.context = context;
        this.clock = clock;
        this.lastLogTime = clock.getAsLong();
    }

    /**
     * Record a downloaded block.
     *
     * @param bytes bytes downloaded
     */
    public void recordDownload(int bytes) {
        downloadedBlocks.incrementAndGet();
        downloadedBytes.addAndGet(bytes);
    }

    /**
     * Record a download request sent.
     */
    public void recordDownloadRequest() {
        downloadRequests.incrementAndGet();
    }

    /**
     * Record an uploaded block.
     *
     * @param bytes bytes uploaded
     */
    public void recordUpload(int bytes) {
        uploadedBlocks.incrementAndGet();
        uploadedBytes.addAndGet(bytes);
        long now = clock.getAsLong();
        synchronized (uploadSamples) {
            uploadSamples.addLast(new long[] {now, bytes});
            pruneSamples(now - RATE_WINDOW_MS);
        }
    }

    /**
     * Record an upload request received.
     */
    public void recordUploadRequest() {
        uploadRequests.incrementAndGet();
    }

    /**
     * Record peer connected.
     */
    public void recordPeerConnected() {
        peersConnected.incrementAndGet();
    }

    /**
     * Record peer unchoked.
     */
    public void recordPeerUnchoked() {
        peersUnchoked.incrementAndGet();
    }

    /**
     * Record peer unchoke removed.
     */
    public void recordPeerChoked() {
        long current = peersUnchoked.get();
        if (current > 0) {
            peersUnchoked.decrementAndGet();
        }
    }

    /**
     * Record peer failure.
     */
    public void recordPeerFailed() {
        peersFailed.incrementAndGet();
    }

    /**
     * Record piece completed.
     */
    public void recordPieceCompleted() {
        piecesCompleted.incrementAndGet();
    }

    /**
     * Set pieces in progress count.
     *
     * @param count number of pieces being downloaded
     */
    public void setPiecesInProgress(int count) {
        piecesInProgress.set(count);
    }

    /**
     * Log aggregated stats if enough time has passed.
     *
     * @param intervalMs          minimum interval between logs
     * @param outstandingRequests number of outstanding block requests
     */
    public void logIfDue(long intervalMs, int outstandingRequests) {
        long now = clock.getAsLong();
        if (now - lastLogTime >= intervalMs) {
            logSummary(outstandingRequests);
            lastLogTime = now;
        }
    }

    /**
     * Log summary statistics.
     *
     * @param outstandingRequests number of outstanding block requests
     */
    public void logSummary(int outstandingRequests) {
        long now = clock.getAsLong();
        long elapsed = now - lastLogTime;

        if (elapsed > 0) {
            // Calculate rates
            long currentDownload = downloadedBytes.get();
            long currentUpload = uploadedBytes.get();
            double downloadRate = (currentDownload - lastDownloadBytes) * 1000.0 / elapsed / 1024.0;
            double uploadRate = (currentUpload - lastUploadBytes) * 1000.0 / elapsed / 1024.0;

            lastDownloadBytes = currentDownload;
            lastUploadBytes = currentUpload;

            logger.info(
                    "[%s] STATS: DL=%d blocks (%.1f KB/s) | UL=%d blocks (%.1f KB/s) | "
                            + "Peers=%d (unchoked=%d, failed=%d) | Pieces: complete=%d, active=%d | "
                            + "Pending requests=%d",
                    context,
                    downloadedBlocks.get(), downloadRate,
                    uploadedBlocks.get(), uploadRate,
                    peersConnected.get(), peersUnchoked.get(), peersFailed.get(),
                    piecesCompleted.get(), piecesInProgress.get(),
                    outstandingRequests);
        }
    }

    /**
     * Force log summary immediately.
     *
     * @param outstandingRequests number of outstanding block requests
     */
    public void forceLog(int outstandingRequests) {
        logSummary(outstandingRequests);
        lastLogTime = clock.getAsLong();
    }

    // Getters
    public long getDownloadedBlocks() {
        return downloadedBlocks.get();
    }

    public long getDownloadedBytes() {
        return downloadedBytes.get();
    }

    public long getUploadedBlocks() {
        return uploadedBlocks.get();
    }

    /** Sliding window used for rate calculation, in milliseconds. */
    public static final long RATE_WINDOW_MS = 5_000;

    /**
     * Upload rate over the sliding window.
     *
     * @return bytes per second
     */
    public long getUploadRateBytesPerSec() {
        long cutoff = clock.getAsLong() - RATE_WINDOW_MS;
        long inWindow = 0;
        synchronized (uploadSamples) {
            pruneSamples(cutoff);
            for (long[] sample : uploadSamples) {
                inWindow += sample[1];
            }
        }
        return inWindow / (RATE_WINDOW_MS / 1000);
    }

    private void pruneSamples(long cutoff) {
        while (!uploadSamples.isEmpty() && uploadSamples.peekFirst()[0] <= cutoff) {
            uploadSamples.pollFirst();
        }
    }

    public long getUploadedBytes() {
        return uploadedBytes.get();
    }

    public long getPeersConnected() {
        return peersConnected.get();
    }

    public long getPeersUnchoked() {
        return peersUnchoked.get();
    }

    public long getPeersFailed() {
        return peersFailed.get();
    }

    public long getPiecesCompleted() {
        return piecesCompleted.get();
    }
}
