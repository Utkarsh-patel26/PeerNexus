package com.example.jtorrent.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.logging.Logger;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

/** The BEP 3 choking rules on a manual clock and a seeded random generator. */
class ChokerBep3Test {

    private final AtomicLong clock = new AtomicLong(1_000_000);
    private Choker choker = choker(3);

    private Choker choker(int slots) {
        return new Choker(slots, Logger.getLogger("choker-test"), clock::get, RandomGenerator.of("L64X128MixRandom"));
    }

    private PeerStats peer(String id, boolean interested) {
        PeerStats stats = choker.addPeer(id);
        stats.setPeerInterested(interested);
        return stats;
    }

    /** Let ten seconds pass in which the peer sent us {@code bytes}, then recompute the rates. */
    private void tick(long seconds) {
        clock.addAndGet(seconds * 1000);
        choker.updateAllRates(10_000);
    }

    /** Ten seconds in which every peer p<i> sent i kB, then a round. */
    private void round(boolean seeding) {
        for (int i = 1; i <= 4; i++) {
            PeerStats stats = choker.getPeerStats("p" + i);
            if (stats != null) {
                stats.recordDownload(i * 1000L);
            }
        }
        tick(10);
        choker.runChokingAlgorithm(seeding);
    }

    @Test
    void whileDownloadingTheBestSendersGetTheRegularSlotsAndOneMorePeerIsUnchokedOptimistically() {
        for (int i = 1; i <= 8; i++) {
            PeerStats stats = peer("p" + i, true);
            stats.recordDownload(i * 10_000L);
        }
        tick(10);

        Set<String> unchoked = choker.runChokingAlgorithm(false);

        assertThat(choker.getRegularUnchokedPeers()).containsExactlyInAnyOrder("p8", "p7", "p6");
        assertThat(unchoked).hasSize(4).contains("p8", "p7", "p6");
        assertThat(choker.getOptimisticUnchokedPeer()).isIn("p1", "p2", "p3", "p4", "p5");
    }

    @Test
    void aPeerThatIsNotInterestedIsNeverUnchokedHoweverFastItSends() {
        peer("fast", false).recordDownload(1_000_000);
        peer("slow", true).recordDownload(10);
        tick(10);

        assertThat(choker.runChokingAlgorithm(false)).containsExactly("slow");
    }

    @Test
    void whileSeedingThePeersThatTakeDataFastestGetTheRegularSlots() {
        for (int i = 1; i <= 6; i++) {
            PeerStats stats = peer("p" + i, true);
            stats.recordUpload(i * 10_000L);
            stats.recordDownload((7 - i) * 10_000L); // the opposite order: must not matter while seeding
        }
        tick(2);

        choker.runChokingAlgorithm(true);

        assertThat(choker.getRegularUnchokedPeers()).containsExactlyInAnyOrder("p6", "p5", "p4");
    }

    @Test
    void theOptimisticSlotKeepsItsPeerForThirtySecondsThenMovesToAnotherPeer() {
        choker = choker(1);
        for (int i = 1; i <= 4; i++) {
            peer("p" + i, true);
        }
        round(false);
        String first = choker.getOptimisticUnchokedPeer();
        assertThat(first).isNotNull().isNotEqualTo("p4");

        round(false);
        round(false);
        assertThat(choker.getOptimisticUnchokedPeer()).as("20 s later: unchanged").isEqualTo(first);

        round(false);
        assertThat(choker.getOptimisticUnchokedPeer()).as("30 s later: rotated").isNotNull().isNotEqualTo(first);
    }

    @Test
    void aNewlyConnectedPeerIsPreferredForTheNextOptimisticSlot() {
        choker = choker(1);
        for (int i = 1; i <= 5; i++) {
            peer("old" + i, true).recordDownload(i * 1000L);
        }
        tick(10);
        choker.runChokingAlgorithm(false);
        for (int round = 0; round < 3; round++) {
            tick(10);
            choker.runChokingAlgorithm(false);
        }
        tick(5);
        peer("fresh", true);
        tick(25);

        choker.runChokingAlgorithm(false);

        assertThat(choker.getOptimisticUnchokedPeer()).isEqualTo("fresh");
    }

    @Test
    void aPeerThatUnchokedUsButSentNothingForAMinuteLosesItsRegularSlot() {
        choker = choker(1);
        PeerStats silent = peer("silent", true);
        silent.setInterested(true);
        silent.setPeerChoked(false);
        silent.recordDownload(1_000_000);
        PeerStats steady = peer("steady", true);
        steady.setInterested(true);
        steady.setPeerChoked(false);
        steady.recordDownload(10_000);
        tick(10); // silent has the better rate

        choker.runChokingAlgorithm(false);
        assertThat(choker.getRegularUnchokedPeers()).as("not yet snubbed").containsExactly("silent");

        for (int i = 0; i < 6; i++) {
            clock.addAndGet(10_000);
            steady.recordDownload(10_000);
        }
        // the rates are not refreshed: silent still carries its old high rate, but it has been silent for 60 s
        choker.runChokingAlgorithm(false);

        assertThat(choker.getRegularUnchokedPeers()).containsExactly("steady");
    }
}
