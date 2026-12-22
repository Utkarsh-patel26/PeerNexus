package com.example.jtorrent.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.jtorrent.peer.PeerConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Global, per-torrent and half-open connection limits are configurable and enforced at connect time. */
@Timeout(20)
class PeerConnectionManagerLimitsTest {

    private PeerConnectionManager manager;

    @BeforeEach
    void setUp() {
        manager = new PeerConnectionManager();
    }

    @AfterEach
    void tearDown() {
        manager.shutdown();
    }

    private static InetSocketAddress peer(int n) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), 40_000 + n);
    }

    private boolean register(int n, String torrent) {
        InetSocketAddress address = peer(n);
        return manager.registerPeer(address, mock(PeerConnection.class), new PeerStats(address.toString(), address),
                torrent);
    }

    @Test
    void rankingFollowsUpdatedScoresIncludingPeersOutsideTheOldTopSet() {
        for (int i = 1; i <= 5; i++) {
            assertThat(register(i, "ranked")).isTrue();
        }
        var peers = manager.getTopPeers(5);
        for (int i = 0; i < peers.size(); i++) {
            peers.get(i).setCombinedScore(10 + i);
        }
        assertThat(manager.getTopPeers(2)).containsExactly(peers.get(4), peers.get(3));
        peers.getFirst().setCombinedScore(99);
        assertThat(manager.getTopPeers(2)).containsExactly(peers.getFirst(), peers.get(4));
    }

    @Test
    void cleanupMeasuresBothDirectionsBeforeEvictingAndExpiresStalledPeers() {
        var now = new java.util.concurrent.atomic.AtomicLong(1);
        PeerStats download = new PeerStats("download", peer(1), now::get);
        PeerStats upload = new PeerStats("upload", peer(2), now::get);
        PeerStats stalled = new PeerStats("stalled", peer(3), now::get);
        for (PeerStats stats : java.util.List.of(download, upload, stalled)) {
            assertThat(manager.registerPeer(stats.getAddress(), mock(PeerConnection.class), stats, "a")).isTrue();
        }

        for (int round = 0; round < 3; round++) {
            now.addAndGet(25_000);
            download.recordDownload(512 * 1024);
            upload.recordUpload(16 * 1024);
            now.addAndGet(5_000);
            manager.cleanup();
            assertThat(manager.getTopPeers(3)).extracting(p -> p.stats)
                    .containsExactlyInAnyOrder(download, upload);
            assertThat(upload.getIdleTime()).isEqualTo(5_000);
        }

        now.addAndGet(30_000);
        manager.cleanup();
        assertThat(manager.getConnectionCount()).isZero();
    }

    @Test
    void theSameEndpointCanServeTwoSwarmsAndALateCloseDoesNotRemoveItsReplacement() throws Exception {
        InetSocketAddress address = peer(1);
        PeerStats stats = new PeerStats(address.toString(), address);
        PeerConnection first = mock(PeerConnection.class);
        PeerConnection other = mock(PeerConnection.class);
        PeerConnection replacement = mock(PeerConnection.class);
        assertThat(manager.registerPeer(address, first, stats, "a")).isTrue();
        assertThat(manager.registerPeer(address, other, stats, "b")).isTrue();
        assertThat(manager.registerPeer(address, replacement, stats, "a")).isFalse();
        assertThat(manager.getConnectionCount()).isEqualTo(2);
        manager.removeTorrent("a");
        org.mockito.Mockito.verify(first).close();
        org.mockito.Mockito.verify(other, org.mockito.Mockito.never()).close();
        assertThat(manager.registerPeer(address, replacement, stats, "a")).isTrue();
        manager.removeConnection("a", address, first, "stale worker");
        assertThat(manager.getConnectionCount("a")).isEqualTo(1);
        assertThat(manager.getConnectionCount("b")).isEqualTo(1);
        org.mockito.Mockito.verify(replacement, org.mockito.Mockito.never()).close();
        manager.removeConnection("a", address, replacement, "done");
        manager.removeTorrent("b");
        assertThat(manager.getConnectionCount()).isZero();
        org.mockito.Mockito.verify(replacement).close();
        org.mockito.Mockito.verify(other).close();
    }

    @Test
    void aPeerThatScoresAboutAsWellAsANewcomerIsNotClosedToMakeRoomForIt() {
        manager.setMaxPeersPerTorrent("a", 1);
        InetSocketAddress address = peer(1);
        PeerStats almostNew = mock(PeerStats.class);
        // a hair below what an unknown peer scores: the figures drift with time and latency, and a peer that is as
        // good as a stranger is not worth a dropped connection (ten dials at once would evict each other)
        org.mockito.Mockito.when(almostNew.getQualityScore())
                .thenReturn(new PeerStats("newcomer").getQualityScore() - 0.5);
        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(manager.registerPeer(address, mock(PeerConnection.class), almostNew, "a")).isTrue();
        manager.endConnect("a");

        assertThat(manager.beginConnect("a")).as("no slot, and nobody bad enough to replace").isFalse();
        assertThat(manager.canAcceptMorePeers("a")).isFalse();
    }

    @Test
    void thePerTorrentLimitIsConfigurableAndANewConnectionIsRefusedAtTheLimit() {
        manager.setMaxPeersPerTorrent("a", 5);

        for (int i = 0; i < 5; i++) {
            assertThat(manager.beginConnect("a")).as("slot %d", i).isTrue();
            assertThat(register(i, "a")).isTrue();
            manager.endConnect("a");
        }

        assertThat(manager.canAcceptMorePeers("a")).isFalse();
        assertThat(manager.beginConnect("a")).as("sixth connection refused").isFalse();
        assertThat(manager.beginConnect("b")).as("another torrent keeps its own allowance").isTrue();
    }

    @Test
    void connectionsStillBeingEstablishedCountAgainstTheLimitSoItCannotBeOvershot() {
        manager.setMaxPeersPerTorrent("a", 3);

        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(manager.beginConnect("a")).as("three are already on their way").isFalse();

        manager.endConnect("a");
        assertThat(manager.beginConnect("a")).as("one failed, so there is room again").isTrue();
    }

    @Test
    void theGlobalLimitCoversAllTorrents() {
        manager.setMaxGlobalPeers(4);
        manager.setMaxPeersPerTorrent("a", 10);
        manager.setMaxPeersPerTorrent("b", 10);

        for (int i = 0; i < 2; i++) {
            assertThat(manager.beginConnect("a")).isTrue();
            assertThat(register(i, "a")).isTrue();
            manager.endConnect("a");
            assertThat(manager.beginConnect("b")).isTrue();
            assertThat(register(10 + i, "b")).isTrue();
            manager.endConnect("b");
        }

        assertThat(manager.beginConnect("a")).isFalse();
        assertThat(manager.beginConnect("b")).isFalse();
        assertThat(register(99, "a")).as("registration is refused too").isFalse();
    }

    @Test
    void closingATorrentDuringHandshakeDoesNotLoseItsReservation() {
        manager.setMaxHalfOpen(2);
        assertThat(manager.beginConnect("a")).isTrue();
        manager.removeTorrent("a");
        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(manager.beginConnect("b")).isFalse();
        manager.endConnect("a");
        assertThat(manager.beginConnect("b")).isTrue();
        manager.endConnect("a");
        manager.endConnect("b");
        assertThat(manager.getHalfOpenCount()).isZero();
    }

    @Test
    void theHalfOpenLimitCapsConnectionsInProgress() {
        manager.setMaxHalfOpen(2);
        manager.setMaxPeersPerTorrent("a", 50);

        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(manager.beginConnect("a")).as("two half-open already").isFalse();
        assertThat(manager.getHalfOpenCount()).isEqualTo(2);
        assertThat(manager.getHalfOpenCount("a")).isEqualTo(2);
        assertThat(manager.getHalfOpenCount("b")).isZero();

        manager.endConnect("a");
        assertThat(manager.beginConnect("a")).isTrue();
    }

    @Test
    void aFreedSlotCanBeTakenAgain() {
        manager.setMaxPeersPerTorrent("a", 1);
        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(register(1, "a")).isTrue();
        manager.endConnect("a");
        assertThat(manager.beginConnect("a")).isFalse();

        manager.removePeer(peer(1), "gone");

        assertThat(manager.beginConnect("a")).isTrue();
    }
}
