package com.example.jtorrent.core;

import com.example.jtorrent.peer.PeerPriority;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.function.Supplier;

/**
 * The peers waiting for a free connection slot. The next one dialled is the one with the highest canonical priority
 * (BEP 40, {@link PeerPriority}) for the address this node is seen at, so that two nodes that are both short of slots pick
 * each other rather than random others; among equal priorities (and while the node's own address is not known) it is the
 * one that waited longest.
 */
final class DialQueue {

  private record RankedPeer(InetSocketAddress address, long priority, long arrival) {
  }

  private static final Comparator<RankedPeer> DIAL_ORDER =
      Comparator.comparingLong(RankedPeer::priority).reversed().thenComparingLong(RankedPeer::arrival);

  private final Supplier<InetAddress> myAddress;
  private final Supplier<Integer> myPort;
  private final LinkedHashSet<InetSocketAddress> waiting = new LinkedHashSet<>();
  private PriorityQueue<RankedPeer> ranked;
  private InetAddress rankedAddress;
  private int rankedPort;
  private long nextArrival;

  DialQueue(Supplier<InetAddress> myAddress, Supplier<Integer> myPort) {
    this.myAddress = myAddress;
    this.myPort = myPort;
  }

  synchronized boolean add(InetSocketAddress peer) {
    if (!waiting.add(peer)) {
      return false;
    }
    if (ranked != null) {
      rank(peer);
    }
    return true;
  }

  synchronized boolean offer(InetSocketAddress peer, int limit) {
    return waiting.size() < limit && add(peer);
  }

  synchronized boolean contains(InetSocketAddress peer) {
    return waiting.contains(peer);
  }

  synchronized int size() {
    return waiting.size();
  }

  synchronized boolean isEmpty() {
    return waiting.isEmpty();
  }

  /** The next peer to dial, removed from the queue, or null when it is empty. */
  synchronized InetSocketAddress poll() {
    if (waiting.isEmpty()) {
      return null;
    }
    InetAddress address = myAddress.get();
    if (address == null) {
      ranked = null;
      rankedAddress = null;
      return waiting.removeFirst();
    }
    int port = myPort.get();
    if (ranked == null || !Objects.equals(rankedAddress, address) || rankedPort != port) {
      rankedAddress = address;
      rankedPort = port;
      ranked = new PriorityQueue<>(waiting.size(), DIAL_ORDER);
      nextArrival = 0;
      waiting.forEach(this::rank);
    }
    InetSocketAddress best = ranked.remove().address();
    waiting.remove(best);
    if (waiting.isEmpty()) {
      ranked = null;
      rankedAddress = null;
    }
    return best;
  }

  private void rank(InetSocketAddress peer) {
    long priority = peer.isUnresolved() ? -1
        : PeerPriority.priority(rankedAddress, rankedPort, peer.getAddress(), peer.getPort());
    ranked.add(new RankedPeer(peer, priority, nextArrival++));
  }
}
