package com.example.jtorrent.core;

import com.example.jtorrent.peer.PeerPriority;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The peers waiting for a free connection slot. The next one dialled is the one with the highest canonical priority
 * (BEP 40, {@link PeerPriority}) for the address this node is seen at, so that two nodes that are both short of slots pick
 * each other rather than random others; among equal priorities (and while the node's own address is not known) it is the
 * one that waited longest.
 */
final class DialQueue {

  private final Supplier<InetAddress> myAddress;
  private final Supplier<Integer> myPort;
  private final List<InetSocketAddress> waiting = new ArrayList<>();

  DialQueue(Supplier<InetAddress> myAddress, Supplier<Integer> myPort) {
    this.myAddress = myAddress;
    this.myPort = myPort;
  }

  synchronized boolean add(InetSocketAddress peer) {
    if (waiting.contains(peer)) {
      return false;
    }
    return waiting.add(peer);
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
    InetAddress mine = myAddress.get();
    int best = 0;
    if (mine != null) {
      long bestPriority = -1;
      int port = myPort.get();
      for (int i = 0; i < waiting.size(); i++) {
        InetSocketAddress peer = waiting.get(i);
        if (peer.getAddress() == null) {
          continue;
        }
        long priority = PeerPriority.priority(mine, port, peer.getAddress(), peer.getPort());
        if (priority > bestPriority) {
          bestPriority = priority;
          best = i;
        }
      }
    }
    return waiting.remove(best);
  }
}
