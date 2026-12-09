package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.scheduler.PeerStats;
import java.util.Locale;

/**
 * Display logic for rows of the peer table; free of any JavaFX dependency.
 */
public final class PeerRowPresenter {

    private PeerRowPresenter() {
    }

    /**
     * Text for the "upload" column of a peer.
     *
     * @param stats statistics of that peer
     * @return rate text such as "2.0 KB/s"
     */
    public static String uploadRateText(PeerStats stats) {
        return formatRate((long) stats.getUploadRateBytesPerSec());
    }

    /**
     * Format a per-peer rate.
     *
     * @param bytesPerSec rate
     * @return text such as "512 B/s", "1.5 KB/s" or "2.00 MB/s"
     */
    public static String formatRate(long bytesPerSec) {
        if (bytesPerSec <= 0) {
            return "0 B/s";
        }
        if (bytesPerSec < 1024) {
            return bytesPerSec + " B/s";
        }
        if (bytesPerSec < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB/s", bytesPerSec / 1024.0);
        }
        return String.format(Locale.ROOT, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0));
    }
}
