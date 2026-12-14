package com.example.jtorrent.net;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/** How a connection to a peer reaches it, as shown in the peer list and the command line. */
public enum PathKind {
  /** Another computer on the same network (private, link-local or loopback address). */
  LAN("LAN"),
  /** Straight to the peer's public IPv6 address. */
  DIRECT_IPV6("direct IPv6"),
  /** Straight to the peer's public IPv4 address (or a port the router forwards). */
  DIRECT_IPV4("direct IPv4"),
  /** A direct connection that needed a hole punched through both routers. */
  PUNCHED("punched"),
  /** Through a relay. */
  RELAY("relay");

  private final String label;

  PathKind(String label) {
    this.label = label;
  }

  /**
   * The text shown to the user.
   *
   * @return for example {@code direct IPv6}
   */
  public String label() {
    return label;
  }

  /**
   * Classify a connection.
   *
   * @param socket the connected socket
   * @param punched whether it came from a hole punch
   * @return the kind of path
   */
  public static PathKind of(Socket socket, boolean punched) {
    if (socket instanceof RelaySocket) {
      return RELAY;
    }
    if (punched) {
      return PUNCHED;
    }
    if (socket.getRemoteSocketAddress() instanceof InetSocketAddress remote && remote.getAddress() != null) {
      return of(remote.getAddress());
    }
    return DIRECT_IPV4;
  }

  /**
   * Classify a peer by its address alone.
   *
   * @param address the peer's address
   * @return LAN for a local address, otherwise direct IPv6 or IPv4
   */
  public static PathKind of(InetAddress address) {
    if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
        || isUniqueLocal(address) || isCarrierGradeShared(address)) {
      return LAN;
    }
    return address instanceof Inet6Address ? DIRECT_IPV6 : DIRECT_IPV4;
  }

  private static boolean isUniqueLocal(InetAddress address) {
    byte[] bytes = address.getAddress();
    return bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
  }

  private static boolean isCarrierGradeShared(InetAddress address) {
    byte[] bytes = address.getAddress();
    return bytes.length == 4 && (bytes[0] & 0xff) == 100 && (bytes[1] & 0xc0) == 64;
  }
}
