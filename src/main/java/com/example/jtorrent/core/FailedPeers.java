package com.example.jtorrent.core;

import java.net.InetSocketAddress;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Addresses that did not answer, and how long to leave them alone: half a minute after the first failure, doubling to
 * half an hour. A real swarm lists many peers that are gone; in a 120 s run of a popular torrent a third of all dials
 * were a second or third try of an address that never answered. A peer that connects is forgotten at once.
 */
final class FailedPeers {

  static final long FIRST_MILLIS = 30_000;
  static final long MAX_MILLIS = 1_800_000;
  /** Past this many addresses the oldest bookkeeping is dropped, so a long session cannot grow it without end. */
  static final int MAX_KEPT = 20_000;

  private record Failure(int count, long until) {
  }

  private final ConcurrentHashMap<InetSocketAddress, Failure> failures = new ConcurrentHashMap<>();

  /** Note that dialling this address failed at {@code now}. */
  void failed(InetSocketAddress address, long now) {
    if (failures.size() >= MAX_KEPT) {
      failures.values().removeIf(f -> f.until() <= now);
      if (failures.size() >= MAX_KEPT) {
        return; // all still waiting: keep what is there rather than grow
      }
    }
    failures.merge(address, new Failure(1, now + FIRST_MILLIS), (old, ignored) -> {
      int count = old.count() + 1;
      long wait = Math.min(MAX_MILLIS, FIRST_MILLIS << Math.min(count - 1, 10));
      return new Failure(count, now + wait);
    });
  }

  /** Note that this address answered. */
  void answered(InetSocketAddress address) {
    failures.remove(address);
  }

  /** @return whether this address failed lately enough that it should not be dialled yet */
  boolean waiting(InetSocketAddress address, long now) {
    Failure failure = failures.get(address);
    return failure != null && now < failure.until();
  }
}
