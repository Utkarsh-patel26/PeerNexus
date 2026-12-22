package com.example.jtorrent.core;

import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class DiscoveryScheduleTest {
  private final DiscoverySchedule schedule = new DiscoverySchedule(0, 0);

  @Test
  void backsOffThenKeepsTryingAndResetsAfterConnection() {
    for (int i = 1; i <= 150; i++) {
      boolean expected = i == 5 || i == 15 || i % 30 == 0;
      assertEquals(expected, schedule.due(TimeUnit.SECONDS.toNanos(i), i * 1000L, true, true, false, false));
    }
    assertFalse(schedule.due(TimeUnit.SECONDS.toNanos(151), 151000, false, true, false, false));
    assertTrue(schedule.due(TimeUnit.SECONDS.toNanos(155), 155000, true, true, false, false));
  }

  @Test
  void wakeAndAddressChangeExpediteDiscoveryWithoutOverlappingRounds() {
    assertTrue(schedule.due(1, 120000, true, true, false, false));
    assertFalse(schedule.due(2, 120001, true, true, false, false));
    assertFalse(schedule.due(3, 120002, true, true, true, true));
    assertTrue(schedule.due(4, 120003, true, true, true, false));
    assertTrue(schedule.due(5, 5000, true, true, false, false));
  }
}
