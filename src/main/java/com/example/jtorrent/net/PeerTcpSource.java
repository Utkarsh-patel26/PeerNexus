package com.example.jtorrent.net;

import com.example.jtorrent.core.IPBanlistManager;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;

/** Optional source IP for outgoing BitTorrent TCP dials. This does not select the OS routing table. */
public final class PeerTcpSource {
  private static final String VARIABLE = "PEERNEXUS_PEER_TCP_SOURCE";
  private static final String MISSING = "Peer TCP source is unavailable. Restore the configured address and click Resume.";
  private static final String INTERFACE = "PEERNEXUS_PEER_TCP_INTERFACE";
  private static final String MOVED = "Peer TCP interface changed. Check the network before clicking Resume.";

  private final boolean requireVpnRoute;
  private final boolean required;
  private final InetAddress source;

  private final String interfaceName;
  private int interfaceIndex = -1;

  PeerTcpSource(String value) {
    this(value, null);
  }

  PeerTcpSource(String value, String interfaceName) {
    this(value, interfaceName, false);
  }

  private PeerTcpSource(String value, String interfaceName, boolean requireVpnRoute) {
    this.requireVpnRoute = requireVpnRoute;
    required = value != null || interfaceName != null || requireVpnRoute;
    source = IPBanlistManager.literal(value);
    this.interfaceName = interfaceName;
  }

  /** One policy per session run. An explicit retry can acquire a recreated interface. */
  public static PeerTcpSource configured() {
    return new PeerTcpSource(System.getenv(VARIABLE), System.getenv(INTERFACE),
        System.getenv("PEERNEXUS_REQUIRE_VPN_ROUTE") != null);
  }

  public boolean required() {
    return required;
  }

  /** Returns a displayable error without echoing any configuration input. */
  public synchronized String problem(String mode) {
    if (!required) {
      return null;
    }
    if (source == null || source.isAnyLocalAddress() || source.isMulticastAddress() || source.isLinkLocalAddress()) {
      return "Set " + VARIABLE + " to a numeric local unicast address and restart PeerNexus.";
    }
    if ("utp".equals(mode)) {
      return "Peer TCP source requires TCP. Choose TCP or Auto and click Resume.";
    }
    try {
      NetworkInterface network = NetworkInterface.getByInetAddress(source);
      if (network == null || !network.isUp() || network.getIndex() < 0) {
        return MISSING;
      }
      if (interfaceName != null && !interfaceName.equals(network.getName())) {
        return "Peer TCP source is on the wrong interface. Check " + INTERFACE + " before clicking Resume.";
      }
      if (interfaceIndex != -1 && interfaceIndex != network.getIndex()) {
        return MOVED;
      }
      if (requireVpnRoute && !vpnRouteAvailable()) {
        return "VPN route unavailable. Restore the isolated VPN default route and click Resume.";
      }
      interfaceIndex = network.getIndex();
      return null;
    } catch (SocketException unavailable) {
      return MISSING;
    }
  }

  // The launcher requires a dedicated Linux namespace. This check provides session feedback.
  // Isolation is enforced by the absence of any other external network device.
  private boolean vpnRouteAvailable() {
    if (interfaceName == null || !(source instanceof java.net.Inet4Address)) {
      return false;
    }
    try (var routes = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("/proc/net/route"));
         var networks = NetworkInterface.networkInterfaces()) {
      return networks.allMatch(n -> n.getName().equals("lo") || n.getName().equals(interfaceName))
          && hasExclusiveDefault(routes, interfaceName);
    } catch (IOException | SecurityException unavailable) {
      return false;
    }
  }

  static boolean hasExclusiveDefault(java.io.BufferedReader routes, String name) throws IOException {
    String header = routes.readLine();
    if (header == null || !header.startsWith("Iface")) {
      return false;
    }
    boolean found = false;
    for (String line; (line = routes.readLine()) != null;) {
      String[] fields = line.trim().split("\\s+");
      if (fields.length < 8 || !fields[0].equals(name)) {
        return false;
      }
      if (fields[1].equals("00000000") && fields[7].equals("00000000")) {
        try {
          int flags = Integer.parseUnsignedInt(fields[3], 16);
          if ((flags & 1) == 0 || (flags & 0x200) != 0) {
            return false;
          }
          found = true;
        } catch (NumberFormatException invalid) {
          return false;
        }
      }
    }
    return found;
  }

  void bind(Socket socket, SocketAddress destination) throws IOException {
    if (!required) {
      return;
    }
    String issue = problem("tcp");
    if (issue != null) {
      throw new BindException(issue);
    }
    if (!(destination instanceof InetSocketAddress peer) || peer.isUnresolved()
        || source.getClass() != peer.getAddress().getClass()) {
      throw new BindException("Peer address family does not match the configured TCP source.");
    }
    socket.bind(new InetSocketAddress(source, 0));
  }

  /** Every attempt, including a reconnect, must acquire the requested source again. */
  public Socket socket(boolean directBuffers) {
    if (directBuffers) {
      return new NioTcpSocket(this);
    }
    if (!required) {
      return new Socket();
    }
    return new Socket() {
      @Override
      public void connect(SocketAddress destination, int timeout) throws IOException {
        PeerTcpSource.this.bind(this, destination);
        super.connect(destination, timeout);
      }
    };
  }
}
