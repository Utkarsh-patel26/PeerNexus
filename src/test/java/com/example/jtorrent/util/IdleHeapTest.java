package com.example.jtorrent.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class IdleHeapTest {

  private final AtomicLong clock = new AtomicLong(1_000_000_000_000L);
  private final AtomicInteger collections = new AtomicInteger();
  private final IdleHeap heap = new IdleHeap(clock::get, collections::incrementAndGet);

  @Test
  void nothingIsCollectedWhenNothingMoved() {
    clock.addAndGet(IdleHeap.QUIET_NANOS * 5);
    assertThat(heap.tick()).isFalse();
    assertThat(collections).hasValue(0);
  }

  @Test
  void nothingIsCollectedWhileDataMoves() {
    heap.rate(1_000_000);
    clock.addAndGet(IdleHeap.QUIET_NANOS - 1);
    assertThat(heap.tick()).isFalse();
    heap.rate(500);
    clock.addAndGet(IdleHeap.QUIET_NANOS - 1);
    assertThat(heap.tick()).as("it moved again, the quiet starts over").isFalse();
    assertThat(collections).hasValue(0);
  }

  @Test
  void itCollectsOnceWhenTheTransferHasBeenQuietLongEnough() {
    heap.rate(1_000_000);
    clock.addAndGet(IdleHeap.QUIET_NANOS);
    assertThat(heap.tick()).isTrue();
    assertThat(heap.tick()).as("only once per transfer").isFalse();
    clock.addAndGet(IdleHeap.QUIET_NANOS * 3);
    assertThat(heap.tick()).isFalse();
    assertThat(collections).hasValue(1);
  }

  @Test
  void aZeroRateIsNotMovement() {
    heap.rate(0);
    clock.addAndGet(IdleHeap.QUIET_NANOS * 2);
    assertThat(heap.tick()).isFalse();
  }
}
