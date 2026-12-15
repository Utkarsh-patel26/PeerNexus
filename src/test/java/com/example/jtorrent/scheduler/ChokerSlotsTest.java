package com.example.jtorrent.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Upload slots follow the upload capacity: a fast uplink shares among more peers, a slow one among few. */
class ChokerSlotsTest {

    @Test
    void theRuleOfThumbGrowsWithTheSquareRootOfTheCapacity() {
        assertThat(Choker.slotsForRate(0, 4)).as("nothing measured: the configured number").isEqualTo(4);
        assertThat(Choker.slotsForRate(20 * 1024, 4)).as("20 kB/s").isEqualTo(4);
        assertThat(Choker.slotsForRate(100 * 1024, 4)).as("100 kB/s").isEqualTo(7);
        assertThat(Choker.slotsForRate(1024 * 1024, 4)).as("1 MB/s").isEqualTo(24);
        assertThat(Choker.slotsForRate(100.0 * 1024 * 1024, 4)).as("never more than 50").isEqualTo(50);
    }

    @Test
    void theConfiguredNumberIsAlwaysTheLeast() {
        assertThat(Choker.slotsForRate(100 * 1024, 12)).isEqualTo(12);
        assertThat(Choker.slotsForRate(-5, 0)).isEqualTo(1);
    }

    @Test
    void moreSlotsMeanMoreRegularPeersAreUnchokedInTheNextRound() {
        Choker choker = new Choker(2);
        for (int i = 0; i < 6; i++) {
            PeerStats peer = choker.addPeer("peer-" + i);
            peer.setPeerInterested(true);
            peer.recordDownload(1000L * (i + 1));
        }
        choker.updateAllRates(1000);
        choker.runChokingAlgorithm();
        assertThat(choker.getRegularUnchokedPeers()).hasSize(2);

        choker.setUploadSlots(5);
        choker.runChokingAlgorithm();

        assertThat(choker.getRegularUnchokedPeers()).hasSize(5);
        assertThat(choker.getUploadSlots()).isEqualTo(5);
    }
}
