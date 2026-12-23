package com.example.jtorrent.room;

import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.relay.Backoff;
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

/**
 * The relay connection of one desktop party, kept up until the party is left. A party on the local network has its relay
 * on the host's own computer; closing the room also closes that listener.
 */
final class PartyConnection implements RoomTransport {
  private final NodeIdentity identity;
  final RelayRoomTransport transport;
  private final Object lock = new Object();
  private RelayServer listener;
  /** The relay opened here to take the party over, until the host has handed it over. */
  private RelayServer prepared;
  private volatile RelayClient client;
  private volatile List<URI> relays = List.of();
  private volatile boolean closed;
  private boolean reconnecting;

  /** What this computer is reached at on the local network now, and whether it still has an address. */
  interface Addresses {
    InetAddress current() throws IOException;

    boolean has(InetAddress address) throws IOException;
  }

  private static final Addresses SYSTEM = new Addresses() {
    @Override
    public InetAddress current() throws IOException {
      return localAddress();
    }

    @Override
    public boolean has(InetAddress address) throws IOException {
      return NetworkInterface.getByInetAddress(address) != null;
    }
  };

  private final Addresses addresses;
  /** Told the new address of the party when this computer hosts it and got another address. */
  private volatile java.util.function.Consumer<URI> moved = address -> { };

  PartyConnection(NodeIdentity identity) {
    this(identity, SYSTEM);
  }

  PartyConnection(NodeIdentity identity, Addresses addresses) {
    this.addresses = addresses;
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
    RelayServer own = listen(address);
    synchronized (lock) {
      listener = own;
    }
    URI uri = addressOf(own, address);
    connect(List.of(uri));
    return uri;
  }

  private RelayServer listen(InetAddress address) throws IOException {
    RelayServer own = new RelayServer(RelayConfig.defaults().sessions(16, 16));
    try {
      own.startRoomOnly(address, identity.nodeId());
    } catch (IOException e) {
      own.close();
      throw e;
    }
    return own;
  }

  private static URI addressOf(RelayServer own, InetAddress address) {
    return URI.create("http://" + address.getHostAddress() + ":" + own.webSocketPort());
  }

  void connect(List<URI> urls) throws IOException {
    relays = List.copyOf(urls);
    dial(urls);
  }

  private void dial(List<URI> urls) throws IOException {
    IOException last = null;
    for (URI url : urls) {
      try {
        RelayClient made = RelayClient.connect(RelayEndpoint.parse(url.toString()), identity, transport.incoming(), null);
        synchronized (lock) {
          if (closed || relays != urls && !relays.equals(urls)) {
            made.close();
            return; // the party was left, or moved to another relay meanwhile
          }
          client = made;
        }
        made.onDisconnect(() -> lost(made));
        return;
      } catch (IOException | IllegalArgumentException e) {
        last = e instanceof IOException io ? io : new IOException(e.getMessage(), e);
      }
    }
    throw new IOException("Cannot reach the party. Check the host is online and the invite is reachable from your network.", last);
  }

  /** The connection to the relay ended: make it again, for as long as the party lasts. */
  private void lost(RelayClient old) {
    synchronized (lock) {
      if (closed || client != old || reconnecting) {
        return;
      }
      reconnecting = true;
    }
    reconnect();
  }

  private void reconnect() {
    Thread.ofPlatform().daemon().name("party-reconnect").start(() -> {
      Backoff wait = new Backoff(300, 5_000, new java.util.Random());
      try {
        while (!closed) {
          RelayClient now = client;
          if (now != null && now.isConnected()) {
            return;
          }
          try {
            followAddress();
            dial(relays);
          } catch (IOException e) {
            java.util.concurrent.TimeUnit.MILLISECONDS.sleep(wait.nextDelayMillis());
          }
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        boolean again;
        synchronized (lock) {
          RelayClient now = client;
          again = !closed && (now == null || !now.isConnected()) && !Thread.currentThread().isInterrupted();
          reconnecting = again;
        }
        if (again) {
          reconnect();
        }
      }
    });
  }

  void onMoved(java.util.function.Consumer<URI> listener) {
    this.moved = listener;
  }

  /**
   * The party runs on this computer and its address is gone (another Wi-Fi, a new lease): nobody can come through the old
   * one, so open the party at the address there is now. Guests cannot be told; they need the new invitation.
   */
  private void followAddress() throws IOException {
    RelayServer old;
    List<URI> before;
    synchronized (lock) {
      old = listener;
      before = relays;
    }
    if (old == null || addresses.has(InetAddress.getByName(before.get(0).getHost()))) {
      return;
    }
    InetAddress address = addresses.current();
    RelayServer own = listen(address);
    URI uri = addressOf(own, address);
    synchronized (lock) {
      if (closed || listener != old) {
        own.close();
        return;
      }
      listener = own;
      relays = List.of(uri);
    }
    old.close();
    moved.accept(uri);
  }

  /** Cut the connection to the relay the way a network does. */
  void dropForTest() {
    client.close();
  }

  /** Whether this computer runs the relay of the party. */
  boolean local() {
    synchronized (lock) {
      return listener != null;
    }
  }

  @Override
  public boolean relayIsHost() {
    List<URI> now = relays;
    return local() || now.size() == 1 && "http".equals(now.get(0).getScheme()) && onThisNetwork(now.get(0).getHost());
  }

  static boolean onThisNetwork(String host) {
    if (host == null || !host.matches("[0-9.]+")) {
      return false;
    }
    try {
      InetAddress ip = InetAddress.getByName(host);
      return ip.isSiteLocalAddress() || ip.isLoopbackAddress();
    } catch (java.net.UnknownHostException e) {
      return false;
    }
  }

  @Override
  public URI prepareToHost() throws IOException {
    if (!relayIsHost()) {
      return null;
    }
    // the address that reaches the host now is on the right network, whatever else this computer is connected to
    RelayClient now = client;
    InetAddress address = now != null && now.localAddress() instanceof Inet4Address mine
        && (mine.isSiteLocalAddress() || mine.isLoopbackAddress()) ? mine : localAddress();
    RelayServer own = listen(address);
    synchronized (lock) {
      if (closed) {
        own.close();
        throw new IOException("The party was left");
      }
      if (prepared != null) {
        prepared.close();
      }
      prepared = own;
    }
    return addressOf(own, address);
  }

  @Override
  public void abandonHosting() {
    synchronized (lock) {
      if (prepared != null) {
        prepared.close();
        prepared = null;
      }
    }
  }

  @Override
  public void probe(URI relay) throws IOException {
    try {
      RelayClient.connect(RelayEndpoint.parse(relay.toString()), NodeIdentity.temporary(), new RelayRoomTransport(
          () -> null, identity).incoming(), null).close();
    } catch (IllegalArgumentException e) {
      throw new IOException(e.getMessage(), e);
    }
  }

  @Override
  public void moveTo(URI relay) {
    RelayClient old;
    RelayServer oldListener;
    synchronized (lock) {
      if (closed) {
        return;
      }
      relays = List.of(relay);
      old = client;
      client = null;
      oldListener = listener;
      listener = prepared; // null unless this computer takes the party over
      prepared = null;
      if (!reconnecting) {
        reconnecting = true;
        reconnect();
      }
    }
    if (old != null) {
      old.close();
    }
    if (oldListener != null) {
      oldListener.close();
    }
  }

  @Override
  public Link dial(byte[] nodeId, byte[] roomTag, java.time.Duration timeout) throws IOException {
    return transport.dial(nodeId, roomTag, timeout);
  }

  @Override
  public void listen(byte[] roomTag, Acceptor acceptor) {
    transport.listen(roomTag, acceptor);
  }

  @Override
  public void unlisten(byte[] roomTag) {
    transport.unlisten(roomTag);
  }

  @Override
  public boolean isReady() {
    return transport.isReady();
  }

  @Override
  public void close() {
    synchronized (lock) {
      closed = true;
      transport.close();
      if (client != null) {
        client.close();
      }
      if (listener != null) {
        listener.close();
      }
      if (prepared != null) {
        prepared.close();
      }
    }
  }
}
