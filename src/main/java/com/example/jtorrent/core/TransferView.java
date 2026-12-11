package com.example.jtorrent.core;

/**
 * Read-only view of a session's transfer figures, shared by every UI surface.
 */
public interface TransferView {

    /**
     * Upload rate over the sliding window.
     *
     * @return bytes per second
     */
    long getUploadRateBytesPerSec();

    /**
     * Download rate over the sliding window.
     *
     * @return bytes per second
     */
    long getDownloadRateBytesPerSec();

    /**
     * Bytes uploaded since the session started (plus any persisted total).
     *
     * @return total uploaded bytes
     */
    long getTotalUploadedBytes();

    /**
     * Peers that completed the handshake and are connected right now.
     *
     * @return connected peer count
     */
    int getConnectedPeerCount();
}
