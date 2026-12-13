package com.example.jtorrent.utp;

import com.example.jtorrent.logging.Logger;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.function.BiConsumer;

/**
 * One UDP socket shared by uTP and the DHT: datagrams that look like uTP go to the multiplexer, everything else to
 * the DHT (when one is attached), as BEP 29 intends.
 */
public final class UdpPort implements AutoCloseable {

  /** Largest datagram read. */
  static final int MAX_DATAGRAM = 65_535;
  /** Socket receive buffer asked for, so bursts of a full congestion window are not dropped by the OS. */
  static final int RECEIVE_BUFFER_BYTES = 4 << 20;

  private static final Logger LOGGER = Logger.getLogger(UdpPort.class);

  private final DatagramSocket socket;
  private final UtpMultiplexer utp;
  private final Thread reader;
  private volatile BiConsumer<byte[], InetSocketAddress> other;
  private final java.util.Map<Integer, BiConsumer<byte[], InetSocketAddress>> byMagic =
      new java.util.concurrent.ConcurrentHashMap<>();
  private volatile boolean closed;

  /**
   * Bind the port and start reading.
   *
   * @param address where to bind (port 0 for any free port)
   * @return the port, carrying uTP on the system clock
   * @throws SocketException if it cannot be bound
   */
  public static UdpPort bind(InetSocketAddress address) throws SocketException {
    DatagramSocket socket = new DatagramSocket(null);
    try {
      socket.setReuseAddress(false);
      socket.setReceiveBufferSize(RECEIVE_BUFFER_BYTES);
      socket.setSendBufferSize(RECEIVE_BUFFER_BYTES);
      socket.bind(address);
    } catch (SocketException e) {
      socket.close();
      throw e;
    }
    return new UdpPort(socket);
  }

  private UdpPort(DatagramSocket socket) {
    this.socket = socket;
    this.utp = UtpMultiplexer.onSystemClock(this::send);
    this.reader = new Thread(this::readLoop, "udp-port-" + socket.getLocalPort());
    this.reader.setDaemon(true);
    this.reader.start();
  }

  /**
   * The uTP connections on this port.
   *
   * @return the multiplexer
   */
  public UtpMultiplexer utp() {
    return utp;
  }

  /**
   * Send everything that is not uTP to this handler (the DHT). Only one handler at a time.
   *
   * @param handler gets each datagram and its sender
   * @return false if another handler is already attached
   */
  public synchronized boolean attachOther(BiConsumer<byte[], InetSocketAddress> handler) {
    if (other != null) {
      return false;
    }
    other = handler;
    return true;
  }

  /**
   * Send datagrams that start with these four bytes to a handler instead of the DHT (hole-punch probes, address
   * discovery answers). The bytes must not look like uTP (the first byte's low nibble is not 1).
   *
   * @param magic four bytes
   * @param handler gets each datagram and its sender
   */
  public void onMagic(byte[] magic, BiConsumer<byte[], InetSocketAddress> handler) {
    if (magic.length != 4 || UtpPacket.looksLikeUtp(java.util.Arrays.copyOf(magic, UtpPacket.HEADER_SIZE),
        UtpPacket.HEADER_SIZE)) {
      throw new IllegalArgumentException("A magic of four bytes that is not uTP is needed");
    }
    byMagic.put(java.nio.ByteBuffer.wrap(magic).getInt(), handler);
  }

  /**
   * Stop handing datagrams with this magic to a handler.
   *
   * @param magic the four bytes given to {@link #onMagic}
   */
  public void removeMagic(byte[] magic) {
    byMagic.remove(java.nio.ByteBuffer.wrap(magic).getInt());
  }

  /**
   * Stop sending datagrams to this handler.
   *
   * @param handler the handler attached before
   */
  public synchronized void detachOther(BiConsumer<byte[], InetSocketAddress> handler) {
    if (other == handler) {
      other = null;
    }
  }

  /**
   * Send a datagram from this port.
   *
   * @param data the bytes
   * @param to where to
   * @throws IOException if it cannot be sent
   */
  public void send(byte[] data, InetSocketAddress to) throws IOException {
    socket.send(new DatagramPacket(data, data.length, to));
  }

  /**
   * The bound port.
   *
   * @return the port number
   */
  public int localPort() {
    return socket.getLocalPort();
  }

  private void readLoop() {
    byte[] buffer = new byte[MAX_DATAGRAM];
    while (!closed) {
      DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
      try {
        socket.receive(packet);
      } catch (IOException e) {
        if (!closed) {
          LOGGER.debug("UDP receive on port %d failed: %s", socket.getLocalPort(), e.getMessage());
        }
        continue;
      }
      InetSocketAddress from = new InetSocketAddress(packet.getAddress(), packet.getPort());
      try {
        if (!utp.offer(buffer, packet.getLength(), from)) {
          BiConsumer<byte[], InetSocketAddress> handler = packet.getLength() >= 4
              ? byMagic.get(java.nio.ByteBuffer.wrap(buffer, 0, 4).getInt()) : null;
          if (handler == null) {
            handler = other;
          }
          if (handler != null) {
            handler.accept(java.util.Arrays.copyOf(buffer, packet.getLength()), from);
          }
        }
      } catch (RuntimeException e) {
        LOGGER.debug("Ignoring a datagram from %s: %s", from, e.getMessage());
      }
    }
  }

  @Override
  public void close() {
    closed = true;
    utp.close();
    socket.close();
  }
}
