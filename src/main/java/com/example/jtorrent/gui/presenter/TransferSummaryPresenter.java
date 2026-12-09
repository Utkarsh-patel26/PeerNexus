package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.core.TransferView;
import java.util.Collection;
import java.util.Locale;

/**
 * Display logic for transfer figures; free of any JavaFX dependency so it is unit-testable.
 */
public final class TransferSummaryPresenter {

    /** Aggregated figures over several sessions. */
    public record Summary(long uploadRate, long uploadedBytes, int peers) {
    }

    private TransferSummaryPresenter() {
    }

    /**
     * Sum the real figures of all sessions.
     *
     * @param views sessions
     * @return totals
     */
    public static Summary summarize(Collection<? extends TransferView> views) {
        long rate = 0;
        long uploaded = 0;
        int peers = 0;
        for (TransferView view : views) {
            rate += view.getUploadRateBytesPerSec();
            uploaded += view.getTotalUploadedBytes();
            peers += view.getConnectedPeerCount();
        }
        return new Summary(rate, uploaded, peers);
    }

    /**
     * Format a rate for the status bar.
     *
     * @param bytesPerSec rate
     * @return text such as "1.5 KB/s"
     */
    public static String formatSpeed(long bytesPerSec) {
        if (bytesPerSec <= 0) {
            return "0 KB/s";
        }
        if (bytesPerSec < 1024) {
            return bytesPerSec + " B/s";
        }
        if (bytesPerSec < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB/s", bytesPerSec / 1024.0);
        }
        return String.format(Locale.ROOT, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0));
    }

    /**
     * Format a byte count for the statistics panel.
     *
     * @param bytes count
     * @return text such as "2.0 MB"
     */
    public static String formatBytes(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }
}
