package com.example.jtorrent.net;

import java.io.IOException;
import java.net.InetSocketAddress;

/**
 * One bound UDP port as the rest of the program sees it: send a datagram, wait for the next one. The system's sockets
 * are one implementation; tests put a network emulator behind the same interface.
 */
public interface DatagramLink extends AutoCloseable {

  /**
   * A datagram that arrived.
   *
   * @param data a buffer holding the bytes (only the first {@code length} are the datagram)
   * @param length the datagram's length
   * @param from where it came from
   */
  record Received(byte[] data, int length, InetSocketAddress from) {
  }

  /**
   * Send a datagram.
   *
   * @param data the bytes
   * @param to where to
   * @throws IOException if it cannot be sent
   */
  void send(byte[] data, InetSocketAddress to) throws IOException;

  /**
   * Wait for the next datagram.
   *
   * @return the datagram, or null once the link is closed
   * @throws IOException if reading fails but the link is still open
   */
  Received receive() throws IOException;

  /**
   * The port this link is bound to.
   *
   * @return the port number
   */
  int localPort();

  @Override
  void close();
}
