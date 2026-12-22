package com.example.jtorrent.core;

import java.util.concurrent.TimeUnit;

/** Per-run retry clock. Tracker minimum intervals are enforced independently by TrackerAnnouncer. */
final class DiscoverySchedule {
  private static final long WAKE_GAP_MS = 15_000;
  private long lastTick;
  private long lastRound;
  private int emptyRounds;

  DiscoverySchedule(long now, long wallMillis) {
    lastRound = now;
    lastTick = wallMillis;
  }

  boolean due(long now, long wallMillis, boolean disconnected, boolean thin, boolean changed, boolean busy) {
    boolean wake = wallMillis - lastTick >= WAKE_GAP_MS || wallMillis < lastTick;
    lastTick = wallMillis;
    if (!disconnected || changed || wake) {
      emptyRounds = 0;
    }
    int seconds = disconnected ? switch (emptyRounds) {
      case 0 -> 5;
      case 1 -> 10;
      case 2 -> 15;
      default -> 30;
    } : thin ? 10 : 30;
    if (busy || (!changed && !wake && now - lastRound < TimeUnit.SECONDS.toNanos(seconds))) {
      return false;
    }
    lastRound = now;
    if (disconnected && !changed && !wake) {
      emptyRounds = Math.min(3, emptyRounds + 1);
    }
    return true;
  }
}
