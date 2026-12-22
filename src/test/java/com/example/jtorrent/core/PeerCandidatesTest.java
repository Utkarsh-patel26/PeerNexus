package com.example.jtorrent.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PeerCandidatesTest {
  @Test
  void retriesRediscoveredPeersOnlyAfterCooldownInThinSwarms() {
    PeerCandidates history = new PeerCandidates(2);
    InetSocketAddress peer = new InetSocketAddress("127.0.0.1", 2001);
    long cooldown = TimeUnit.SECONDS.toNanos(90);
    assertTrue(history.accept(peer, 0, true));
    assertFalse(history.accept(peer, cooldown - 1, true));
    assertFalse(history.accept(peer, cooldown, false));
    assertTrue(history.accept(peer, cooldown, true));
    assertFalse(history.accept(peer, cooldown + 1, true));
    history.reset();
    assertTrue(history.accept(peer, cooldown + 2, false));
  }

  @Test
  void boundedHistoryEvictsOldest() {
    PeerCandidates history = new PeerCandidates(1);
    InetSocketAddress peer = new InetSocketAddress("127.0.0.1", 2001);
    assertTrue(history.accept(peer, 0, false));
    assertTrue(history.accept(new InetSocketAddress("127.0.0.1", 2002), 1, false));
    assertTrue(history.accept(peer, 2, false));
  }
}
