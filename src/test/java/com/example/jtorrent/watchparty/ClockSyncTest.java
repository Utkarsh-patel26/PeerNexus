package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;
import org.junit.jupiter.api.Test;

class ClockSyncTest {

    /** One exchange between a member whose clock is {@code skew} behind the host's, with the given delays each way. */
    private static void exchange(ClockSync sync, long memberTime, long skew, long there, long back) {
        long t0 = memberTime;
        long t1 = t0 + skew + there; // the host's clock when it gets the ping
        long t2 = t1 + 1; // it answers a moment later
        long t3 = t2 - skew + back; // the member's clock when the answer is in
        sync.add(t0, t1, t2, t3);
    }

    @Test
    void withoutExchangesThereIsNoOffsetAndItIsNotReady() {
        ClockSync sync = new ClockSync();

        assertThat(sync.offsetMillis()).isZero();
        assertThat(sync.isReady()).isFalse();
        assertThat(sync.bestRoundTripMillis()).isEqualTo(-1);
    }

    @Test
    void symmetricDelaysGiveTheExactOffset() {
        ClockSync sync = new ClockSync();
        for (int i = 0; i < 5; i++) {
            exchange(sync, 1_000L * i, 7_000, 80, 80);
        }

        assertThat(sync.isReady()).isTrue();
        assertThat(sync.offsetMillis()).isEqualTo(7_000);
    }

    @Test
    void aNegativeOffsetIsFoundToo() {
        ClockSync sync = new ClockSync();
        for (int i = 0; i < 4; i++) {
            exchange(sync, 5_000L * i, -2_500, 60, 60);
        }

        assertThat(sync.offsetMillis()).isEqualTo(-2_500);
    }

    @Test
    void oneExchangeThatWasSlowOneWayDoesNotMoveTheOffsetMuch() {
        ClockSync sync = new ClockSync();
        for (int i = 0; i < 7; i++) {
            exchange(sync, 1_000L * i, 3_000, 70, 70);
        }
        exchange(sync, 8_000, 3_000, 70, 1_900); // the answer got stuck behind something

        assertThat(sync.offsetMillis()).isBetween(2_990L, 3_010L);
    }

    @Test
    void withDelaysBetween50And200TheMedianOfTheBestIsWithin30Milliseconds() {
        Random random = new Random(7);
        ClockSync sync = new ClockSync();
        for (int i = 0; i < 16; i++) {
            exchange(sync, 1_000L * i, -4_321, 50 + random.nextInt(151), 50 + random.nextInt(151));
        }

        assertThat(Math.abs(sync.offsetMillis() + 4_321)).isLessThan(30);
    }

    @Test
    void onlyTheLatestExchangesAreKept() {
        ClockSync sync = new ClockSync();
        for (int i = 0; i < ClockSync.CAPACITY; i++) {
            exchange(sync, 1_000L * i, 100, 40, 40);
        }
        for (int i = 0; i < ClockSync.CAPACITY; i++) {
            exchange(sync, 100_000 + 1_000L * i, 900, 40, 40); // the clocks moved apart
        }

        assertThat(sync.size()).isEqualTo(ClockSync.CAPACITY);
        assertThat(sync.offsetMillis()).isEqualTo(900);
    }

    @Test
    void anExchangeWithAClockThatWentBackwardsIsLeftOut() {
        ClockSync sync = new ClockSync();

        sync.add(1_000, 5_000, 5_001, 900);
        sync.add(1_000, 5_000, 4_000, 1_100);

        assertThat(sync.size()).isZero();
    }

    @Test
    void resetForgetsEverything() {
        ClockSync sync = new ClockSync();
        for (int i = 0; i < 5; i++) {
            exchange(sync, 1_000L * i, 7_000, 80, 80);
        }

        sync.reset();

        assertThat(sync.isReady()).isFalse();
        assertThat(sync.offsetMillis()).isZero();
    }
}
