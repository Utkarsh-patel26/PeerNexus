package com.example.jtorrent.core;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.Map;

/**
 * The address the swarm sees this node at, learned from what peers say in the extension handshake ({@code yourip}, BEP 10).
 * One peer can say anything, so an address counts only when at least three peers said it and it is the one most said.
 */
final class ExternalAddress {

  private static final int VOTES_NEEDED = 3;

  private final Map<InetAddress, Integer> votes = new HashMap<>();
  private volatile InetAddress agreed;

  /** Take one peer's {@code yourip} (4 or 16 bytes; anything else is ignored). */
  synchronized void vote(Object yourip) {
    if (!(yourip instanceof byte[] bytes) || (bytes.length != 4 && bytes.length != 16)) {
      return;
    }
    InetAddress address;
    try {
      address = InetAddress.getByAddress(bytes);
    } catch (UnknownHostException e) {
      return;
    }
    if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isMulticastAddress()) {
      return;
    }
    int count = votes.merge(address, 1, Integer::sum);
    if (count >= VOTES_NEEDED && (agreed == null || count > votes.getOrDefault(agreed, 0))) {
      agreed = address;
    }
  }

  /** The address, or null while fewer than three peers agree. */
  InetAddress get() {
    return agreed;
  }
}
