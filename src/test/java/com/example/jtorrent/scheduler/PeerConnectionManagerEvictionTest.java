package com.example.jtorrent.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;

import com.example.jtorrent.core.PeerScoring;
import com.example.jtorrent.peer.PeerConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** At the connection limit the worst peer is replaced by a newcomer, but never a peer that is feeding us. */
@Timeout(20)
class PeerConnectionManagerEvictionTest {

    private final AtomicLong clock = new AtomicLong(1_000_000);
    private final PeerScoring scoring = new PeerScoring(3, ip -> { });
    private PeerConnectionManager manager;

    @BeforeEach
    void setUp() {
        manager = new PeerConnectionManager(scoring);
        manager.setMaxPeersPerTorrent("t", 2);
    }

    @AfterEach
    void tearDown() {
        manager.shutdown();
    }

    private static InetSocketAddress address(int n) {
        return new InetSocketAddress(n < 10 ? "127.0.0." + (n + 10) : "127.0.1." + n, 40_000 + n);
    }

    private PeerStats stats(int n, long bytesPerSecond, int failures) {
        PeerStats stats = new PeerStats("p" + n, address(n), clock::get);
        stats.recordDownload(bytesPerSecond * 10);
        for (int i = 0; i < failures; i++) {
            stats.recordFailure();
        }
        clock.addAndGet(10_000);
        stats.updateRates(10_000);
        return stats;
    }

    private PeerConnection register(int n, long bytesPerSecond, int failures) {
        PeerConnection connection = mock(PeerConnection.class);
        assertThat(manager.registerPeer(address(n), connection, stats(n, bytesPerSecond, failures), "t")).isTrue();
        return connection;
    }

    @Test
    void theLowestScoringPeerIsClosedToMakeRoomForANewcomer() {
        PeerConnection good = register(1, 500 * 1024, 0);
        PeerConnection bad = register(2, 0, 10);

        assertThat(manager.beginConnect("t")).isTrue();

        verify(bad).close();
        verify(good, never()).close();
        assertThat(manager.getConnectionCount("t")).isEqualTo(1);
    }

    @Test
    void aPeerThatKeepsFeedingUsIsNeverEvictedEvenIfItsRequestsOftenFail() {
        PeerConnection feeding = register(1, 200 * 1024, 10);
        PeerConnection alsoFeeding = register(2, 100 * 1024, 10);

        assertThat(manager.beginConnect("t")).isFalse();

        verify(feeding, never()).close();
        verify(alsoFeeding, never()).close();
        assertThat(manager.getConnectionCount("t")).isEqualTo(2);
    }

    @Test
    void whenEveryConnectedPeerIsBetterThanAnUnknownOneTheNewcomerIsRefused() {
        PeerConnection a = register(1, 500 * 1024, 0);
        PeerConnection b = register(2, 400 * 1024, 0);

        assertThat(manager.beginConnect("t")).isFalse();

        verify(a, never()).close();
        verify(b, never()).close();
    }

    @Test
    void aPeerWithCorruptPiecesOnItsRecordIsEvictedFirstWhateverItsSpeed() throws Exception {
        PeerConnection fine = register(1, 0, 0);
        PeerConnection corrupt = register(2, 0, 0);
        scoring.recordHashFailure(address(2), 7);
        scoring.recordHashFailure(address(2), 8);
        manager.updateAllScores();

        assertThat(manager.beginConnect("t")).isTrue();

        verify(corrupt).close();
        verify(fine, never()).close();
    }
}
