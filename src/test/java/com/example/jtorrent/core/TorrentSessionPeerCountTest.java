package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TorrentSessionPeerCountTest {

    @TempDir
    Path tempDir;

    private TorrentSession session;

    private static InetSocketAddress peer(int port) {
        return new InetSocketAddress("127.0.0.1", port);
    }

    @BeforeEach
    void setUp() {
        session = new TorrentSession(URI.create("file:///none.torrent"), tempDir, new Config(),
                Logger.getLogger("peer-count-test"));
    }

    @Test
    void countIsZeroWithNoPeers() {
        assertThat(session.getConnectedPeerCount()).isZero();
    }

    @Test
    void countTracksHandshakedPeersAndDropsWhenOneDisconnects() {
        session.onPeerHandshakeComplete(peer(7001));
        session.onPeerHandshakeComplete(peer(7002));
        session.onPeerHandshakeComplete(peer(7003));
        assertThat(session.getConnectedPeerCount()).isEqualTo(3);

        session.onPeerDisconnected(peer(7002));

        assertThat(session.getConnectedPeerCount()).isEqualTo(2);
    }

    @Test
    void samePeerReportedTwiceIsCountedOnce() {
        session.onPeerHandshakeComplete(peer(7001));
        session.onPeerHandshakeComplete(peer(7001));

        assertThat(session.getConnectedPeerCount()).isEqualTo(1);
    }

    @Test
    void disconnectingAnUnknownPeerChangesNothing() {
        session.onPeerHandshakeComplete(peer(7001));

        session.onPeerDisconnected(peer(9999));

        assertThat(session.getConnectedPeerCount()).isEqualTo(1);
    }
}
