package com.example.jtorrent.core;

import java.net.InetSocketAddress;

/** What the peer table can do to a running session's peers. */
public interface PeerControl {

  /**
   * Close the connection to a peer and return its outstanding requests to the pool.
   *
   * @param address peer address
   * @return true if there was such a connection
   */
  boolean disconnectPeer(InetSocketAddress address);

  /**
   * Ban an IP address and close its connections.
   *
   * @param ip IPv4 or IPv6 literal
   * @return number of connections closed
   */
  int banPeer(String ip);
}
