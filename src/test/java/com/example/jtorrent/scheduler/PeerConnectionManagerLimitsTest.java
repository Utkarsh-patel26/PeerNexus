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
    void theHalfOpenLimitCapsConnectionsInProgress() {
        manager.setMaxHalfOpen(2);
        manager.setMaxPeersPerTorrent("a", 50);

        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(manager.beginConnect("a")).isTrue();
        assertThat(manager.beginConnect("a")).as("two half-open already").isFalse();
        assertThat(manager.getHalfOpenCount()).isEqualTo(2);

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
