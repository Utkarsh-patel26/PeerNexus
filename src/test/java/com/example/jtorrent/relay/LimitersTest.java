package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class LimitersTest {

    private final AtomicLong nanos = new AtomicLong();

    @Test
    void aBucketLetsABurstThroughThenMakesTheCallerWaitForTheDebt() {
        TokenBucket bucket = new TokenBucket(1000, 500, nanos::get);

        assertThat(bucket.take(500)).isZero();
        assertThat(bucket.take(1000)).as("1000 bytes over the burst at 1000 bytes a second is one second")
                .isEqualTo(1_000_000_000L);
    }

    @Test
    void theBucketRefillsWithTimeButNeverAboveTheBurst() {
        TokenBucket bucket = new TokenBucket(1000, 500, nanos::get);
        bucket.take(500);

        nanos.addAndGet(250_000_000L);
        assertThat(bucket.take(250)).as("a quarter second gave 250 tokens").isZero();

        nanos.addAndGet(60_000_000_000L);
        assertThat(bucket.take(500)).isZero();
        assertThat(bucket.take(500)).as("a minute of rest did not bank more than the burst")
                .isEqualTo(500_000_000L);
    }

    @Test
    void aRateOfZeroMeansNoLimit() {
        assertThat(new TokenBucket(0, 1, nanos::get).take(Long.MAX_VALUE / 4)).isZero();
    }

    @Test
    void aLimiterAllowsTheLimitPerKeyInTheWindowAndNoMore() {
        AtomicLong millis = new AtomicLong();
        RateLimiter limiter = new RateLimiter(3, 1000, millis::get);

        assertThat(limiter.tryAcquire("1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquire("1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquire("1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquire("1.1.1.1")).isFalse();
        assertThat(limiter.tryAcquire("2.2.2.2")).as("another address has its own allowance").isTrue();

        millis.addAndGet(1000);
        assertThat(limiter.tryAcquire("1.1.1.1")).as("the window has passed").isTrue();
    }

    @Test
    void aRefusedEventIsNotCountedSoAWellBehavedClientRecovers() {
        AtomicLong millis = new AtomicLong();
        RateLimiter limiter = new RateLimiter(1, 1000, millis::get);
        limiter.tryAcquire("a");
        for (int i = 0; i < 50; i++) {
            millis.addAndGet(10);
            assertThat(limiter.tryAcquire("a")).isFalse();
        }

        millis.addAndGet(500);

        assertThat(limiter.tryAcquire("a")).isTrue();
    }
}
