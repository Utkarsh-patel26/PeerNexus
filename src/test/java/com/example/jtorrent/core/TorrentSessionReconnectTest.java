package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.storage.BlockRequest;
import com.example.jtorrent.storage.BlockRequestTracker;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A peer drops and comes back from the same address. The old connection's clean-up may run after the new connection
 * has registered, and it must not take the new connection out. No sockets: the order of events is set by the test.
 */
class TorrentSessionReconnectTest {

    private static final InetSocketAddress PEER = new InetSocketAddress("127.0.0.1", 6881);

    @TempDir
    Path tempDir;

    private TorrentSession session;
    private BlockRequestTracker tracker;

    private void session() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("out"), config,
                Logger.getLogger("reconnect"), new ManualPeriodic());
        tracker = new BlockRequestTracker();
        session.setRequestTracker(tracker);
    }

    @Test
    void theOldConnectionEndingAfterTheNewOneRegisteredLeavesTheNewOneInPlace() throws Exception {
        session();
        ActivePeer oldConnection = new ActivePeer(PEER, null, null);
        ActivePeer newConnection = new ActivePeer(PEER, null, null);
        session.registerActivePeer(PEER, oldConnection);
        session.registerActivePeer(PEER, newConnection);

        boolean wasOurs = session.releaseActivePeer(PEER, oldConnection);

        assertThat(wasOurs).as("the entry was no longer the old connection's").isFalse();
        assertThat(session.activePeerAt(PEER)).isSameAs(newConnection);
    }

    @Test
    void theNewConnectionEndingRemovesItself() throws Exception {
        session();
        ActivePeer connection = new ActivePeer(PEER, null, null);
        session.registerActivePeer(PEER, connection);

        assertThat(session.releaseActivePeer(PEER, connection)).isTrue();
        assertThat(session.activePeerAt(PEER)).isNull();
    }

    @Test
    void whatWasAskedOfADeadConnectionIsGivenBackWhicheverOrderTheyEnd() throws Exception {
        session();
        ActivePeer oldConnection = new ActivePeer(PEER, null, null);
        ActivePeer newConnection = new ActivePeer(PEER, null, null);
        session.registerActivePeer(PEER, oldConnection);
        tracker.addRequest(new BlockRequest(0, 0, 16384, PEER));
        tracker.addRequest(new BlockRequest(0, 16384, 16384, PEER));
        session.registerActivePeer(PEER, newConnection);

        session.releaseActivePeer(PEER, oldConnection);

        assertThat(tracker.getRequestCount(PEER)).as("blocks of the dead connection can be asked again").isZero();
        assertThat(tracker.isRequested(0, 0)).isFalse();
    }

    @Test
    void aLateDisconnectDoesNotCancelTheReplacementConnectionsRequests() throws Exception {
        session();
        ActivePeer old = new ActivePeer(PEER, null, null);
        ActivePeer current = new ActivePeer(PEER, null, null);
        session.registerActivePeer(PEER, old);
        tracker.addRequest(new BlockRequest(0, 0, 16384, PEER));
        session.registerActivePeer(PEER, current);
        tracker.addRequest(new BlockRequest(1, 0, 16384, PEER));

        session.releaseActivePeer(PEER, old);
        assertThat(tracker.isRequested(0, 0)).isFalse();
        assertThat(tracker.isRequested(1, 0)).isTrue();
        session.releaseActivePeer(PEER, current);
        assertThat(tracker.getTotalRequestCount()).isZero();
    }

    @Test
    void aConnectionThatNeverRegisteredRemovesNothingOfAnother() throws Exception {
        session();
        ActivePeer other = new ActivePeer(PEER, null, null);
        session.registerActivePeer(PEER, other);

        session.releaseActivePeer(PEER, null);

        assertThat(session.activePeerAt(PEER)).isSameAs(other);
    }
}
