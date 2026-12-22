package com.example.jtorrent.room;

import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.relay.RelayClient;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayEndpoint;
import com.example.jtorrent.relay.RelayServer;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.util.List;
import java.util.Locale;

/** Resources owned only by a desktop party. Closing the room also closes its listener. */
final class PartyConnection implements AutoCloseable {
  private RelayServer listener;
  private volatile RelayClient client;
  private final NodeIdentity identity;
  final RelayRoomTransport transport;

  PartyConnection(NodeIdentity identity) {
    this.identity = identity;
    transport = new RelayRoomTransport(() -> client, identity);
  }

  static InetAddress localAddress() throws IOException {
    InetAddress fallback = null;
    var devices = NetworkInterface.getNetworkInterfaces();
    while (devices.hasMoreElements()) {
      NetworkInterface device = devices.nextElement();
      if (!device.isUp() || device.isLoopback() || device.isVirtual()) {
        continue;
      }
      String name = (device.getName() + " " + device.getDisplayName()).toLowerCase(Locale.ROOT);
      if (name.contains("virtualbox") || name.contains("hyper-v") || name.contains("vmware")
          || name.contains("wi-fi direct") || name.contains("docker")) {
        continue;
      }
      for (var address : device.getInterfaceAddresses()) {
        InetAddress ip = address.getAddress();
        if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) {
          if (name.contains("wi-fi") || name.contains("wifi") || name.contains("wlan") || name.contains("wireless")) {
            return ip;
          }
          if (fallback == null) {
            fallback = ip;
          }
        }
      }
    }
    if (fallback == null) {
      throw new IOException("Connect to Wi-Fi or Ethernet with a private IPv4 address, or enter an internet relay.");
    }
    return fallback;
  }

  URI host(InetAddress address) throws IOException {
    listener = new RelayServer(RelayConfig.defaults().sessions(16, 16));
    listener.startRoomOnly(address, identity.nodeId());
    URI uri = URI.create("http://" + address.getHostAddress() + ":" + listener.webSocketPort());
    connect(List.of(uri));
    return uri;
  }

  void connect(List<URI> urls) throws IOException {
    IOException last = null;
    for (URI url : urls) {
      try {
        client = RelayClient.connect(RelayEndpoint.parse(url.toString()), identity, transport.incoming(), null);
        return;
      } catch (IOException e) {
        last = e;
      }
    }
    throw new IOException("Cannot reach the party. Check the host is online and the invite is reachable from your network.", last);
  }

  boolean local() {
    return listener != null;
  }

  @Override
  public void close() {
    transport.close();
    if (client != null) {
      client.close();
    }
    if (listener != null) {
      listener.close();
    }
  }
}
