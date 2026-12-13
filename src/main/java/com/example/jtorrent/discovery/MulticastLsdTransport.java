package com.example.jtorrent.discovery;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;

/** The real transport: the BEP 14 multicast group on every interface that supports multicast. */
public final class MulticastLsdTransport implements LsdTransport {

  /** The UDP port of BEP 14. */
  public static final int PORT = 6771;

  private final MulticastSocket socket;
  private final InetSocketAddress group;
  private final String host;

  private MulticastLsdTransport(MulticastSocket socket, InetSocketAddress group, String host) {
    this.socket = socket;
    this.group = group;
    this.host = host;
  }

  /**
   * Join the IPv4 group 239.192.152.143.
   *
   * @return the transport
   * @throws IOException if no interface can join it
   */
  public static MulticastLsdTransport ipv4() throws IOException {
    return open(InetAddress.getByName("239.192.152.143"), LsdMessage.IPV4_HOST);
  }

  /**
   * Join the IPv6 group ff15::efc0:988f.
   *
   * @return the transport
   * @throws IOException if no interface can join it
   */
  public static MulticastLsdTransport ipv6() throws IOException {
    return open(InetAddress.getByName("ff15::efc0:988f"), LsdMessage.IPV6_HOST);
  }

  private static MulticastLsdTransport open(InetAddress groupAddress, String host) throws IOException {
    MulticastSocket socket = new MulticastSocket(null);
    try {
      socket.setReuseAddress(true);
      socket.bind(new InetSocketAddress(PORT));
      socket.setTimeToLive(1);
      InetSocketAddress group = new InetSocketAddress(groupAddress, PORT);
      int joined = 0;
      for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
        if (!nif.isUp() || !nif.supportsMulticast() || nif.isVirtual()) {
          continue;
        }
        boolean family = Collections.list(nif.getInetAddresses()).stream()
            .anyMatch(a -> a.getClass() == groupAddress.getClass());
        if (!family) {
          continue;
        }
        try {
          socket.joinGroup(group, nif);
          joined++;
        } catch (IOException e) {
          // this interface cannot join (no route for the group); the others may
          continue;
        }
      }
      if (joined == 0) {
        throw new SocketException("No network interface could join " + groupAddress.getHostAddress());
      }
      return new MulticastLsdTransport(socket, group, host);
    } catch (IOException | RuntimeException e) {
      socket.close();
      throw e;
    }
  }

  @Override
  public String host() {
    return host;
  }

  @Override
  public void send(byte[] message) throws IOException {
    socket.send(new DatagramPacket(message, message.length, group));
  }

  @Override
  public Received receive() throws IOException {
    byte[] buffer = new byte[LsdMessage.MAX_SIZE];
    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
    try {
      socket.receive(packet);
    } catch (SocketException e) {
      if (socket.isClosed()) {
        return null;
      }
      throw e;
    }
    return new Received(buffer, packet.getLength(), packet.getAddress());
  }

  @Override
  public void close() {
    socket.close();
  }
}
