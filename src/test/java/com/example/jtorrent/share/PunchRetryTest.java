package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class PunchRetryTest {

    @Test
    void failedTriesAreSeparatedByGrowingWaitsAndTheLoopEndsWhenTheConnectionIsOpen() throws Exception {
        List<Long> waits = new ArrayList<>();
        AtomicInteger tries = new AtomicInteger();
        boolean[] direct = {false};

        PunchRetry.run(() -> !direct[0], () -> {
            int n = tries.incrementAndGet();
            direct[0] = n == 4;
            return direct[0];
        }, new RetryBackoff(2_000, 60_000, 0, new Random(1)), waits::add);

        assertThat(tries).hasValue(4);
        assertThat(waits).as("no real time passes; the waits are only recorded").containsExactly(2_000L, 4_000L,
                8_000L);
    }

    @Test
    void aTryThatSucceedsStartsTheWaitsOverWhenTheLinkIsLostAgain() throws Exception {
        List<Long> waits = new ArrayList<>();
        boolean[] results = {false, false, true, false, false};
        int[] next = {0};

        PunchRetry.run(() -> next[0] < results.length, () -> results[next[0]++],
            new RetryBackoff(2_000, 60_000, 0, new Random(1)), waits::add);

        assertThat(waits).as("4 s was the next wait before the success; after it the wait is the first one again")
            .containsExactly(2_000L, 4_000L, 2_000L, 4_000L);
    }

    @Test
    void theFirstRetryComesWellBeforeThirtySeconds() throws Exception {
        List<Long> waits = new ArrayList<>();
        int[] left = {2};

        PunchRetry.run(() -> left[0]-- > 0, () -> false, RetryBackoff.forPunching(), waits::add);

        assertThat(waits.get(0)).isLessThan(5_000L);
        assertThat(waits.stream().mapToLong(Long::longValue).sum()).as("two failures wait far less than the old 30 s")
                .isLessThan(15_000L);
    }

    @Test
    void whenTheLinkIsDirectNothingIsTriedAtAll() throws Exception {
        AtomicInteger tries = new AtomicInteger();

        PunchRetry.run(() -> false, () -> {
            tries.incrementAndGet();
            return true;
        }, RetryBackoff.fixed(10), millis -> { });

        assertThat(tries).hasValue(0);
    }
}
