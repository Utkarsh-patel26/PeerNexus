package com.example.jtorrent.utp;

import com.example.jtorrent.logging.Logger;
import java.io.IOException;
import com.example.jtorrent.net.DatagramLink;
import com.example.jtorrent.net.SystemDatagramLink;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.function.BiConsumer;

/**
 * One UDP socket shared by uTP and the DHT: datagrams that look like uTP go to the multiplexer, everything else to
 * the DHT (when one is attached), as BEP 29 intends.
 */
public final class UdpPort implements AutoCloseable {

  private static final Logger LOGGER = Logger.getLogger(UdpPort.class);

  private final DatagramLink link;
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
    return over(SystemDatagramLink.bind(address));
  }

  /**
   * Carry uTP and the rest over any datagram link (the system's, or an emulated network's) on the system clock.
   *
   * @param link the port's link
   * @return the port
   */
  public static UdpPort over(DatagramLink link) {
    return new UdpPort(link);
  }

  private UdpPort(DatagramLink link) {
    this.link = link;
    this.utp = UtpMultiplexer.onSystemClock(this::send);
    this.reader = new Thread(this::readLoop, "udp-port-" + link.localPort());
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
    link.send(data, to);
  }

  /**
   * The bound port.
   *
   * @return the port number
   */
  public int localPort() {
    return link.localPort();
  }

  private void readLoop() {
    while (!closed) {
      DatagramLink.Received packet;
      try {
        packet = link.receive();
      } catch (IOException e) {
        if (!closed) {
          LOGGER.debug("UDP receive on port %d failed: %s", link.localPort(), e.getMessage());
        }
        continue;
      }
      if (packet == null) {
        return; // the link is closed
      }
      byte[] buffer = packet.data();
      int length = packet.length();
      InetSocketAddress from = packet.from();
      try {
        if (!utp.offer(buffer, length, from)) {
          BiConsumer<byte[], InetSocketAddress> handler = length >= 4
              ? byMagic.get(java.nio.ByteBuffer.wrap(buffer, 0, 4).getInt()) : null;
          if (handler == null) {
            handler = other;
          }
          if (handler != null) {
            handler.accept(java.util.Arrays.copyOf(buffer, length), from);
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
    link.close();
  }
}
