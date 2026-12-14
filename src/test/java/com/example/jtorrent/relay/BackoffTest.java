package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class BackoffTest {

  /** A "random" source that always returns the lowest or the highest value it is asked for. */
  private static RandomGenerator always(boolean high) {
    return new RandomGenerator() {
      @Override
      public long nextLong() {
        return high ? Long.MAX_VALUE : 0;
      }

      @Override
      public long nextLong(long bound) {
        return high ? bound - 1 : 0;
      }

      @Override
      public long nextLong(long origin, long bound) {
        return high ? bound - 1 : origin;
      }
    };
  }

  @Test
  void theCeilingDoublesFromTheBaseUpToTheMaximum() {
    Backoff backoff = new Backoff(1000, 8000, always(true));

    assertThat(backoff.nextDelayMillis()).isEqualTo(1000);
    assertThat(backoff.nextDelayMillis()).isEqualTo(2000);
    assertThat(backoff.nextDelayMillis()).isEqualTo(4000);
    assertThat(backoff.nextDelayMillis()).isEqualTo(8000);
    assertThat(backoff.nextDelayMillis()).as("never above the maximum").isEqualTo(8000);
  }

  @Test
  void jitterNeverTakesLessThanHalfOfTheCeiling() {
    Backoff backoff = new Backoff(1000, 8000, always(false));

    assertThat(backoff.nextDelayMillis()).isEqualTo(500);
    assertThat(backoff.nextDelayMillis()).isEqualTo(1000);
  }

  @Test
  void aResetStartsOverFromTheBase() {
    Backoff backoff = new Backoff(1000, 8000, always(true));
    backoff.nextDelayMillis();
    backoff.nextDelayMillis();

    backoff.reset();

    assertThat(backoff.nextDelayMillis()).isEqualTo(1000);
  }

  @Test
  void aHugeNumberOfFailuresDoesNotOverflow() {
    Backoff backoff = new Backoff(1000, 60_000, always(true));
    long last = 0;
    for (int i = 0; i < 200; i++) {
      last = backoff.nextDelayMillis();
    }
    assertThat(last).isEqualTo(60_000);
  }

  @Test
  void aBaseAboveTheMaximumIsHeldToTheMaximum() {
    Backoff backoff = new Backoff(10_000, 3_000, always(true));

    assertThat(backoff.nextDelayMillis()).isEqualTo(3_000);
  }
}
