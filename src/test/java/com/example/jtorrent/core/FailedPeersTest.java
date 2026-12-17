package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import org.junit.jupiter.api.Test;

/** How long an address that did not answer is left alone. */
class FailedPeersTest {

    private static final InetSocketAddress PEER = InetSocketAddress.createUnresolved("203.0.113.9", 6881);
    private static final InetSocketAddress OTHER = InetSocketAddress.createUnresolved("203.0.113.10", 6881);

    @Test
    void anAddressThatNeverFailedIsNotWaiting() {
        assertThat(new FailedPeers().waiting(PEER, 0)).isFalse();
    }

    @Test
    void afterAFailureItWaitsHalfAMinuteAndThenMayBeTriedAgain() {
        FailedPeers failed = new FailedPeers();
        failed.failed(PEER, 1_000);

        assertThat(failed.waiting(PEER, 1_000 + FailedPeers.FIRST_MILLIS - 1)).isTrue();
        assertThat(failed.waiting(PEER, 1_000 + FailedPeers.FIRST_MILLIS)).isFalse();
        assertThat(failed.waiting(OTHER, 1_001)).as("another address is not affected").isFalse();
    }

    @Test
    void eachFurtherFailureDoublesTheWaitUpToHalfAnHour() {
        FailedPeers failed = new FailedPeers();
        long now = 0;
        long[] expected = {30_000, 60_000, 120_000, 240_000, 480_000, 960_000, 1_800_000, 1_800_000};
        for (long wait : expected) {
            failed.failed(PEER, now);
            assertThat(failed.waiting(PEER, now + wait - 1)).as("waiting %d", wait).isTrue();
            assertThat(failed.waiting(PEER, now + wait)).as("free after %d", wait).isFalse();
            now += wait;
        }
    }

    @Test
    void anAddressThatAnsweredIsForgottenAndStartsOverAtTwoMinutes() {
        FailedPeers failed = new FailedPeers();
        failed.failed(PEER, 0);
        failed.failed(PEER, 200_000);

        failed.answered(PEER);
        assertThat(failed.waiting(PEER, 200_001)).isFalse();
        failed.failed(PEER, 300_000);

        assertThat(failed.waiting(PEER, 300_000 + FailedPeers.FIRST_MILLIS)).isFalse();
    }

    @Test
    void theBookkeepingDoesNotGrowWithoutEnd() {
        FailedPeers failed = new FailedPeers();
        for (int i = 0; i < FailedPeers.MAX_KEPT + 500; i++) {
            failed.failed(InetSocketAddress.createUnresolved("h" + i, 1), 0);
        }

        assertThat(failed.waiting(InetSocketAddress.createUnresolved("h0", 1), 1)).isTrue();
        assertThat(failed.waiting(InetSocketAddress.createUnresolved("h" + (FailedPeers.MAX_KEPT + 400), 1), 1))
                .as("over the cap the new ones are not kept").isFalse();
        // once the waits are over there is room again
        failed.failed(OTHER, FailedPeers.FIRST_MILLIS + 5);
        assertThat(failed.waiting(OTHER, FailedPeers.FIRST_MILLIS + 6)).isTrue();
    }
}
