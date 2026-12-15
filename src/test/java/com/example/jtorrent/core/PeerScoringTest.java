package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PeerScoringTest {

    private final List<InetAddress> banned = new ArrayList<>();

    private static InetSocketAddress peer(String ip, int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(ip), port);
    }

    @Test
    void aPeerIsHandedToTheBanHandlerOnceItsThirdCorruptPieceIsRecorded() throws Exception {
        PeerScoring scoring = new PeerScoring(3, banned::add);

        scoring.recordHashFailure(peer("10.0.0.7", 51000), 1);
        scoring.recordHashFailure(peer("10.0.0.7", 51001), 2);
        assertThat(banned).as("two corrupt pieces are tolerated").isEmpty();
        scoring.recordHashFailure(peer("10.0.0.7", 51002), 3);

        assertThat(banned).containsExactly(InetAddress.getByName("10.0.0.7"));
        assertThat(scoring.getHashFailures(peer("10.0.0.7", 1))).as("counted per IP, not per port").isEqualTo(3);
    }

    @Test
    void theLimitIsConfigurableAndOtherAddressesAreNotAffected() throws Exception {
        PeerScoring scoring = new PeerScoring(1, banned::add);

        scoring.recordHashFailure(peer("10.0.0.8", 1), 0);
        scoring.recordTimeout(peer("10.0.0.9", 1));

        assertThat(banned).containsExactly(InetAddress.getByName("10.0.0.8"));
    }

    @Test
    void failuresLowerTheScoreAndGoodPiecesRaiseItWithinBounds() throws Exception {
        PeerScoring scoring = new PeerScoring(10, banned::add);
        InetSocketAddress peer = peer("10.0.0.5", 1);
        assertThat(scoring.getPeerScore(peer)).isEqualTo(100);

        scoring.recordHashFailure(peer, 0);
        assertThat(scoring.getPeerScore(peer)).isEqualTo(50);
        assertThat(scoring.shouldDeprioritize(peer)).isFalse();
        scoring.recordProtocolViolation(peer, "x");
        assertThat(scoring.shouldDeprioritize(peer)).isTrue();

        for (int i = 0; i < 100; i++) {
            scoring.rewardGoodPiece(peer);
        }
        assertThat(scoring.getPeerScore(peer)).isEqualTo(150);
    }

    @Test
    @org.junit.jupiter.api.Timeout(60)
    void corruptPiecesRecordedByHashThreadsAtTheSameTimeStillBanTheSenderExactlyOnce() throws Exception {
        int rounds = 300;
        int threads = 8;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < rounds; round++) {
                java.util.concurrent.CopyOnWriteArrayList<InetAddress> bans =
                        new java.util.concurrent.CopyOnWriteArrayList<>();
                PeerScoring scoring = new PeerScoring(3, bans::add);
                java.util.concurrent.CyclicBarrier together = new java.util.concurrent.CyclicBarrier(threads);
                List<java.util.concurrent.Future<?>> done = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    int piece = t;
                    done.add(pool.submit(() -> {
                        together.await();
                        scoring.recordHashFailure(peer("10.0.0.9", 51000), piece);
                        return null;
                    }));
                }
                for (java.util.concurrent.Future<?> f : done) {
                    f.get();
                }
                assertThat(bans).as("round " + round).hasSize(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
