package com.example.jtorrent.peer;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.zip.CRC32C;

/**
 * Canonical peer priority (BEP 40): a number for a pair of peers that both of them compute the same, so that the
 * connections a swarm keeps are the same ones from either end and a flood of connections cannot push out the others.
 *
 * <p>{@code priority = crc32c(sort(masked_client_ip, masked_peer_ip))}, with the two masked addresses (or, for the same
 * address, the two ports) put in order, smaller first. The mask keeps less of the address the further apart the two are, so
 * that a peer cannot choose its priority by choosing its address freely.
 */
public final class PeerPriority {

  private PeerPriority() {
  }

  /**
   * The priority of the pair.
   *
   * @param mine this node's address as the other peer sees it
   * @param myPort this node's port
   * @param theirs the other peer's address
   * @param theirPort its port
   * @return the priority, an unsigned 32-bit number in a long; the higher the more wanted
   */
  public static long priority(InetAddress mine, int myPort, InetAddress theirs, int theirPort) {
    byte[] a = mine.getAddress();
    byte[] b = theirs.getAddress();
    byte[] first;
    byte[] second;
    if (a.length == b.length && Arrays.equals(a, b)) {
      first = new byte[] {(byte) (Math.min(myPort, theirPort) >>> 8), (byte) Math.min(myPort, theirPort)};
      second = new byte[] {(byte) (Math.max(myPort, theirPort) >>> 8), (byte) Math.max(myPort, theirPort)};
    } else {
      byte[] maskedA = masked(a, sharedBytes(a, b));
      byte[] maskedB = masked(b, sharedBytes(a, b));
      if (Arrays.compareUnsigned(maskedA, maskedB) <= 0) {
        first = maskedA;
        second = maskedB;
      } else {
        first = maskedB;
        second = maskedA;
      }
    }
    CRC32C crc = new CRC32C();
    crc.update(first, 0, first.length);
    crc.update(second, 0, second.length);
    return crc.getValue();
  }

  /** How many leading bytes the two addresses have in common (0 when they are of different families). */
  private static int sharedBytes(byte[] a, byte[] b) {
    if (a.length != b.length) {
      return 0;
    }
    int same = 0;
    while (same < a.length && a[same] == b[same]) {
      same++;
    }
    return same;
  }

  /**
   * Apply the mask: IPv4 keeps the first two bytes and 0x55 in the last two; from the same /16 the first three bytes and
   * 0x55; from the same /24 all. IPv6 keeps 6 bytes and 0x55 in the rest, then one more byte for each byte the two share
   * beyond the first six (the /48, /56, /64 steps of the specification).
   */
  private static byte[] masked(byte[] address, int shared) {
    byte[] out = address.clone();
    int keep;
    if (address.length == 4) {
      keep = shared >= 3 ? 4 : shared >= 2 ? 3 : 2;
    } else {
      keep = Math.min(address.length, shared >= 6 ? shared + 1 : 6);
    }
    for (int i = keep; i < out.length; i++) {
      out[i] = (byte) (out[i] & 0x55);
    }
    return out;
  }
}
