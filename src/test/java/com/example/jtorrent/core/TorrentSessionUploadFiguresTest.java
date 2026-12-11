package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import java.net.URI;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TorrentSessionUploadFiguresTest {

    @TempDir
    Path tempDir;

    private TorrentSession idleSession() {
        return new TorrentSession(URI.create("file:///none.torrent"), tempDir, new Config(),
                Logger.getLogger("test"));
    }

    @Test
    void idleSessionReportsExactlyZeroUploadAcrossManyReads() {
        TorrentSession session = idleSession();

        for (int tick = 0; tick < 100; tick++) {
            assertThat(session.getUploadRateBytesPerSec()).isZero();
            assertThat(session.getTotalUploadedBytes()).isZero();
        }
    }

    @Test
    void connectedPeerCountIsZeroBeforeAnyPeerHandshake() {
        assertThat(idleSession().getConnectedPeerCount()).isZero();
    }
}
