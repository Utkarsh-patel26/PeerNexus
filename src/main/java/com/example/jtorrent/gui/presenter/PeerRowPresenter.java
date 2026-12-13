package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.core.ActivePeer;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.scheduler.PeerStats;
import java.util.BitSet;
import java.util.Locale;

/**
 * Display logic for rows of the peer table; free of any JavaFX dependency.
 */
public final class PeerRowPresenter {

    /** One row of the peer table: the same columns for inbound and outbound peers. */
    public record PeerRow(String address, String client, String flags, String downloadRate,
            String uploadRate, double progress, boolean seeder, boolean choked, String via) {
    }

    private PeerRowPresenter() {
    }

    /**
     * Build the table row of a peer.
     *
     * @param peer active peer (inbound or outbound)
     * @return row with display text for every column
     */
    public static PeerRow row(ActivePeer peer) {
        PeerConnection connection = peer.getConnection();
        var addr = peer.getAddress();
        StringBuilder flags = new StringBuilder();
        if (connection.peerInterested()) {
            flags.append('I');
        }
        if (connection.amInterested()) {
            flags.append('i');
        }
        if (connection.peerChoking()) {
            flags.append('C');
        }
        if (connection.amChoking()) {
            flags.append('c');
        }
        if (connection.peerSupportsExtensions()) {
            flags.append('E');
        }
        return new PeerRow(
                addr.getAddress().getHostAddress() + ":" + addr.getPort(),
                clientName(connection.remotePeerId()),
                flags.toString(),
                formatRate((long) peer.getDownloadRate()),
                uploadRateText(peer.getStats()),
                progress(connection.getPeerBitfield(), connection.getTotalPieces()),
                connection.isPeerSeeder(),
                connection.peerChoking(),
                connection.pathKind().label());
    }

    private static double progress(BitSet bitfield, int totalPieces) {
        if (bitfield == null || totalPieces <= 0) {
            return 0.0;
        }
        return (double) bitfield.cardinality() / totalPieces;
    }

    private static String clientName(byte[] peerId) {
        if (peerId == null || peerId.length < 8) {
            return "Unknown";
        }
        if (peerId[0] == '-' && peerId[7] == '-') {
            return new String(peerId, 1, 2) + " "
                    + String.format("%c.%c.%c.%c", peerId[3], peerId[4], peerId[5], peerId[6]);
        }
        return "Unknown";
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
