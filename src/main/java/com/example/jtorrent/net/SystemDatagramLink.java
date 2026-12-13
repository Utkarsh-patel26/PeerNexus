package com.example.jtorrent.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;

/** A UDP port of the operating system. */
public final class SystemDatagramLink implements DatagramLink {

  /** Largest datagram read. */
  static final int MAX_DATAGRAM = 65_535;
  /** Socket buffer asked for, so bursts of a full congestion window are not dropped by the OS. */
  static final int BUFFER_BYTES = 4 << 20;

  private final DatagramSocket socket;

  private SystemDatagramLink(DatagramSocket socket) {
    this.socket = socket;
  }

  /**
   * Bind a port.
   *
   * @param address where to bind (port 0 for any free port)
   * @return the link
   * @throws SocketException if it cannot be bound
   */
  public static SystemDatagramLink bind(InetSocketAddress address) throws SocketException {
    DatagramSocket socket = new DatagramSocket(null);
    try {
      socket.setReuseAddress(false);
      socket.setReceiveBufferSize(BUFFER_BYTES);
      socket.setSendBufferSize(BUFFER_BYTES);
      socket.bind(address);
    } catch (SocketException e) {
      socket.close();
      throw e;
    }
    return new SystemDatagramLink(socket);
  }

  @Override
  public void send(byte[] data, InetSocketAddress to) throws IOException {
    socket.send(new DatagramPacket(data, data.length, to));
  }

  @Override
  public Received receive() throws IOException {
    byte[] buffer = new byte[MAX_DATAGRAM];
    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
    try {
      socket.receive(packet);
    } catch (SocketException e) {
      if (socket.isClosed()) {
        return null;
      }
      throw e;
    }
    return new Received(buffer, packet.getLength(), new InetSocketAddress(packet.getAddress(), packet.getPort()));
  }

  @Override
  public int localPort() {
    return socket.getLocalPort();
  }

  @Override
  public void close() {
    socket.close();
  }
}
