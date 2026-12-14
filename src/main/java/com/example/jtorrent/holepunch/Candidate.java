package com.example.jtorrent.holepunch;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * An address a node could be reached at, and where it came from.
 *
 * @param address the address and port
 * @param kind how the node learnt it
 */
public record Candidate(InetSocketAddress address, Kind kind) {

  /** Where an address came from, best first: a router mapping is the most reliable, a local address the least. */
  public enum Kind {
    /** A port the router was asked to forward (UPnP, NAT-PMP, PCP). */
    MAPPED,
    /** The address a relay saw this node's packets come from. */
    REFLEXIVE,
    /** An address of one of this machine's interfaces. */
    HOST
  }

  /** Most candidates a message may carry; more are cut off when reading. */
  public static final int MAX = 16;

  /**
   * Sort for trying: IPv6 first (no NAT to cross), then mapped, reflexive and host addresses.
   *
   * @param candidates the candidates
   * @return a new list in the order to try them
   */
  public static List<Candidate> inOrderToTry(List<Candidate> candidates) {
    List<Candidate> sorted = new ArrayList<>(candidates);
    sorted.sort(Comparator.<Candidate, Integer>comparing(c -> c.address().getAddress() instanceof Inet6Address ? 0 : 1)
        .thenComparing(c -> c.kind().ordinal()));
    return sorted;
  }

  /**
   * Write candidates as: count, then for each kind (1 byte), address length (4 or 16), address, port (2 bytes).
   *
   * @param candidates up to {@link #MAX}; more are not written
   * @return the bytes
   */
  public static byte[] encode(List<Candidate> candidates) {
    int count = Math.min(MAX, candidates.size());
    ByteBuffer out = ByteBuffer.allocate(1 + count * (1 + 1 + 16 + 2));
    out.put((byte) count);
    for (Candidate c : candidates.subList(0, count)) {
      byte[] ip = c.address().getAddress().getAddress();
      out.put((byte) c.kind().ordinal()).put((byte) ip.length).put(ip).putShort((short) c.address().getPort());
    }
    byte[] bytes = new byte[out.position()];
    out.flip().get(bytes);
    return bytes;
  }

  /**
   * Read candidates from the network; anything malformed (a port of 0, a multicast or unspecified address, a bad
   * length, a truncated list) makes the whole list invalid.
   *
   * @param in the buffer, positioned at the count
   * @return the candidates
   * @throws IllegalArgumentException if the bytes are not a valid list
   */
  public static List<Candidate> decode(ByteBuffer in) {
    if (!in.hasRemaining()) {
      throw new IllegalArgumentException("No candidate count");
    }
    int count = in.get() & 0xff;
    if (count > MAX) {
      throw new IllegalArgumentException("Too many candidates: " + count);
    }
    List<Candidate> list = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      if (in.remaining() < 2) {
        throw new IllegalArgumentException("Truncated candidate");
      }
      int kind = in.get() & 0xff;
      int length = in.get() & 0xff;
      if (kind >= Kind.values().length || (length != 4 && length != 16) || in.remaining() < length + 2) {
        throw new IllegalArgumentException("Bad candidate");
      }
      byte[] ip = new byte[length];
      in.get(ip);
      int port = in.getShort() & 0xffff;
      try {
        InetAddress address = InetAddress.getByAddress(ip);
        if (port == 0 || address.isAnyLocalAddress() || address.isMulticastAddress()) {
          throw new IllegalArgumentException("Unusable candidate address");
        }
        list.add(new Candidate(new InetSocketAddress(address, port), Kind.values()[kind]));
      } catch (java.net.UnknownHostException e) {
        throw new IllegalArgumentException("Bad candidate address", e);
      }
    }
    return list;
  }
}
