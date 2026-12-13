package com.example.jtorrent.discovery;

import java.io.IOException;
import java.net.InetAddress;

/** Sends announcements to the local network and receives other nodes' announcements. */
public interface LsdTransport extends AutoCloseable {

  /**
   * A datagram that arrived.
   *
   * @param data its bytes
   * @param length how many of them were received
   * @param source the address it came from
   */
  record Received(byte[] data, int length, InetAddress source) {
  }

  /**
   * The Host header for announcements sent through this transport.
   *
   * @return for example {@link LsdMessage#IPV4_HOST}
   */
  String host();

  /**
   * Send an announcement to everybody on the local network.
   *
   * @param message the datagram
   * @throws IOException if it cannot be sent
   */
  void send(byte[] message) throws IOException;

  /**
   * Wait for the next datagram.
   *
   * @return the datagram, or null when the transport was closed
   * @throws IOException if receiving fails
   */
  Received receive() throws IOException;

  @Override
  void close();
}
