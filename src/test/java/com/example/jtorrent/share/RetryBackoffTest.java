package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class RetryBackoffTest {

    @Test
    void theFirstRetryIsQuickAndEachOneAfterItIsTwiceAsLongUpToTheCeiling() {
        RetryBackoff backoff = new RetryBackoff(2_000, 60_000, 0, new Random(1));
        List<Long> waits = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            waits.add(backoff.nextMillis());
        }
        assertThat(waits).containsExactly(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L, 60_000L);
    }

    @Test
    void theWaitsAreSpreadByAtMostTheJitterAndNotAllTheSame() {
        List<Long> firsts = new ArrayList<>();
        Random random = new Random(7);
        for (int node = 0; node < 50; node++) {
            firsts.add(new RetryBackoff(2_000, 60_000, 0.25, random).nextMillis());
        }
        assertThat(firsts).allMatch(w -> w >= 1_500 && w <= 2_500);
        assertThat(firsts.stream().distinct().count()).as("nodes that failed together do not retry together")
                .isGreaterThan(10);
    }

    @Test
    void aSuccessStartsTheNextFailureFromTheShortWaitAgain() {
        RetryBackoff backoff = new RetryBackoff(2_000, 60_000, 0, new Random(1));
        backoff.nextMillis();
        backoff.nextMillis();
        backoff.reset();
        assertThat(backoff.nextMillis()).isEqualTo(2_000L);
    }

    @Test
    void nonsenseSettingsAreRefused() {
        assertThatThrownBy(() -> new RetryBackoff(0, 10, 0, new Random())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetryBackoff(10, 5, 0, new Random())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetryBackoff(5, 10, 2, new Random())).isInstanceOf(IllegalArgumentException.class);
    }
}
