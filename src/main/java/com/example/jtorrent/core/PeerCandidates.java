package com.example.jtorrent.core;

import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;

/** Per-download dial history. The discovery callback holds the monitor when updating it. */
final class PeerCandidates {
  private static final long RETRY_NANOS = TimeUnit.SECONDS.toNanos(90);
  private final LinkedHashMap<InetSocketAddress, Long> attempts = new LinkedHashMap<>();
  private final int limit;

  PeerCandidates(int limit) {
    this.limit = limit;
  }

  boolean accept(InetSocketAddress address, long now, boolean thinSwarm) {
    Long previous = attempts.get(address);
    if (previous != null && (!thinSwarm || now - previous < RETRY_NANOS)) {
      return false;
    }
    attempts.putLast(address, now);
    if (attempts.size() > limit) {
      attempts.pollFirstEntry();
    }
    return true;
  }

  void reset() {
    attempts.clear();
  }
}
