package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class SlidingRateTest {

    @Test
    void mixedTrafficMatchesIndependentWindowAcrossExpiryReuseAndLongPauses() {
        var clock = new AtomicLong();
        var rate = new SlidingRate(clock::get, 1500);
        var random = new java.util.Random(42);
        var buckets = new long[1500];
        long sum = 0;
        for (int ms = 0; ms < 30000; ms++) {
            clock.set(ms);
            int index = ms % buckets.length;
            sum -= buckets[index];
            buckets[index] = 0;
            if (ms % 7000 < 5000) {
                for (int n = random.nextInt(4); n > 0; n--) {
                    int bytes = random.nextInt(16385);
                    rate.record(bytes);
                    buckets[index] += bytes;
                    sum += bytes;
                }
            }
            if (ms % 73 == 0) {
                assertThat(rate.bytesInWindow()).isEqualTo(sum);
                assertThat(rate.bytesPerSecond()).isEqualTo(sum * 1000 / 1500);
            }
        }
        clock.set(Long.MAX_VALUE);
        rate.record(42);
        assertThat(rate.bytesInWindow()).isEqualTo(42);
    }

    @Test
    void combinesTransfersInTheSameMillisecondAndExpiresEachMillisecondSeparately() {
        var clock = new AtomicLong(10);
        var rate = new SlidingRate(clock::get, 1000);
        rate.record(16);
        rate.record(32);
        clock.incrementAndGet();
        rate.record(64);

        clock.set(1009);
        assertThat(rate.bytesInWindow()).isEqualTo(112);
        clock.incrementAndGet();
        assertThat(rate.bytesInWindow()).isEqualTo(64);
        clock.incrementAndGet();
        assertThat(rate.bytesInWindow()).isZero();
        rate.record(128);
        assertThat(rate.bytesPerSecond()).isEqualTo(128);
    }

    @Test
    void aClockAdjustmentKeepsSamplesInExpiryOrder() {
        var clock = new AtomicLong(2000);
        var rate = new SlidingRate(clock::get, 1000);
        rate.record(8);
        clock.set(1990);
        rate.record(16);
        clock.set(2001);
        rate.record(32);

        clock.set(3000);
        assertThat(rate.bytesInWindow()).isEqualTo(32);
        clock.incrementAndGet();
        assertThat(rate.bytesInWindow()).isZero();
    }
}
