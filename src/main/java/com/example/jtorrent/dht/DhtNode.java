package com.example.jtorrent.dht;

import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.parser.BencodeParser;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal Kademlia DHT node implementing BEP 5.
 * Phase 1.2.2: Enhanced with bootstrap retry and fallback support.
 */
public final class DhtNode implements AutoCloseable {

  private static final int K = 8; // K-bucket size
  private static final int ALPHA = 3; // Parallel lookup count
  private static final int MAX_PACKET_SIZE = 8192;
  private static final long REFRESH_CHECK_MILLIS = 60_000;
  private static final long BOOTSTRAP_GRACE_MILLIS = 500;

  // Fallback bootstrap nodes (public DHT routers)
  private static final List<InetSocketAddress> FALLBACK_BOOTSTRAP_NODES = List.of(
      InetSocketAddress.createUnresolved("router.bittorrent.com", 6881),
      InetSocketAddress.createUnresolved("dht.transmissionbt.com", 6881),
      InetSocketAddress.createUnresolved("router.utorrent.com", 6881),
      InetSocketAddress.createUnresolved("dht.libtorrent.org", 25401));

  private static final Logger LOGGER = Logger.getLogger(DhtNode.class);

  private final DhtSettings settings;
  private final DhtBootstrap configuredBootstrap;
  private final List<InetSocketAddress> fallbackBootstrap;
  private final java.nio.file.Path stateFile;
  private final byte[] nodeId;
  private final DatagramSocket socket;
  /** The UDP port shared with uTP, when the node runs on one (then {@link #socket} is null). */
  private final com.example.jtorrent.utp.UdpPort sharedPort;
  private final java.util.function.BiConsumer<byte[], InetSocketAddress> sharedHandler = this::handleMessage;
  private final RoutingTable routingTable;
  private final PeerStore peerStorage;
  private final Map<String, PendingRequest> pendingRequests;
  private final ItemStore items;
  private final AtomicInteger transactionCounter;
  private static final long TOKEN_ROTATION_MILLIS = 5 * 60 * 1000L;
  private byte[] secretCurrent;
  private byte[] secretPrevious;
  private long lastSecretRotation;
  private final java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
  private final AtomicBoolean running;
  private final Thread receiveThread;
  private final Runnable cancelMaintenance;

  /**
   * Create a DHT node.
   *
   * @param port UDP port to listen on
   * @throws SocketException if socket cannot be created
   */
  public DhtNode(int port) throws SocketException {
    this(DhtSettings.onPort(port));
  }

  /**
   * Create a DHT node from explicit settings (clock, random source, socket, timeouts).
   *
   * @param settings environment of the node
   * @throws SocketException if the socket cannot be opened
   */
  public DhtNode(DhtSettings settings) throws SocketException {
    this.settings = settings;
    configuredBootstrap = settings.bootstrap();
    fallbackBootstrap = settings.fallbackBootstrap();
    stateFile = settings.stateFile();
    LoadedState saved = loadState(stateFile);
    this.nodeId = saved != null ? saved.id : generateNodeId(settings);
    com.example.jtorrent.utp.UdpPort port = settings.sharedPort();
    if (port != null && port.attachOther(sharedHandler)) {
      this.sharedPort = port;
      this.socket = null;
    } else {
      this.sharedPort = null;
      this.socket = settings.socketOpener().open();
    }
    this.peerStorage = new PeerStore(settings.clock());
    this.pendingRequests = new ConcurrentHashMap<>();
    this.items = new ItemStore(settings.clock(), 2000, 2 * 60 * 60 * 1000L);
    this.transactionCounter = new AtomicInteger(settings.random().nextInt());
    // a full bucket pings its oldest contact before replacing it
    this.routingTable = new RoutingTable(nodeId, settings.clock(),
        contact -> query(contact.address, "ping", new HashMap<>()).handle((r, t) -> t == null));
    this.secretCurrent = newSecret();
    this.secretPrevious = newSecret();
    this.lastSecretRotation = settings.clock().getAsLong();
    this.running = new AtomicBoolean(true);
    if (socket != null) {
      this.receiveThread = new Thread(this::receiveLoop, "DHT-Receive");
      this.receiveThread.setDaemon(true);
      this.receiveThread.start();
    } else {
      this.receiveThread = null;
    }
    if (saved != null) {
      saved.contacts.forEach(c -> routingTable.seen(c.id, c.address));
    }
    this.cancelMaintenance = settings.timer().schedule(REFRESH_CHECK_MILLIS, this::refreshStaleBucketsQuietly);
  }

  /** The persisted identity and good nodes of an earlier run. */
  private record LoadedState(byte[] id, List<Contact> contacts) {
  }

  /** Read the state file; a missing, unreadable or corrupt file means a fresh start. */
  private static LoadedState loadState(java.nio.file.Path file) {
    if (file == null || !java.nio.file.Files.isRegularFile(file)) {
      return null;
    }
    try {
      Object parsed = new BencodeParser(java.nio.file.Files.readAllBytes(file)).parse();
      if (parsed instanceof Map<?, ?> map && map.get("id") instanceof byte[] id && id.length == 20) {
        List<Contact> contacts = new ArrayList<>();
        if (map.get("nodes") instanceof byte[] nodes) {
          contacts.addAll(CompactNodes.decode4(nodes));
        }
        if (map.get("nodes6") instanceof byte[] nodes6) {
          contacts.addAll(CompactNodes.decode6(nodes6));
        }
        return new LoadedState(id.clone(), contacts);
      }
    } catch (Exception e) {
      LOGGER.warn("Ignoring unreadable DHT state %s: %s", file, e.getMessage());
    }
    return null;
  }

  /**
   * Save the node id and the routing table to the configured state file (no-op without one).
   * Called when the node is closed; written to a temporary file first so a crash cannot corrupt it.
   */
  void saveState() {
    java.nio.file.Path file = stateFile;
    if (file == null) {
      return;
    }
    try {
      List<Contact> contacts = routingTable.all();
      Map<String, Object> state = new HashMap<>();
      state.put("id", nodeId);
      state.put("nodes", CompactNodes.encode4(contacts));
      state.put("nodes6", CompactNodes.encode6(contacts));
      java.nio.file.Path parent = file.toAbsolutePath().getParent();
      java.nio.file.Files.createDirectories(parent);
      java.nio.file.Path temp = java.nio.file.Files.createTempFile(parent, "dht", ".tmp");
      java.nio.file.Files.write(temp, BencodeParser.encode(state));
      java.nio.file.Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
          java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    } catch (Exception e) {
      LOGGER.warn("Could not save DHT state to %s: %s", file, e.getMessage());
    }
  }

  /**
   * Generate a random 20-byte node ID.
   *
   * @return node ID
   */
  private static byte[] generateNodeId(DhtSettings settings) {
    byte[] id = new byte[20];
    settings.random().nextBytes(id);
    return id;
  }

  /**
   * Get node ID.
   *
   * @return 20-byte node ID
   */
  public byte[] getNodeId() {
    return nodeId;
  }

  /**
   * Contacts known and peers stored right now.
   *
   * @return the counts
   */
  public Stats stats() {
    return new Stats(routingTable.all().size(), peerStorage.count());
  }

  /**
   * What the node knows right now.
   *
   * @param nodes contacts in the routing table
   * @param peers peer addresses stored for announced torrents
   */
  public record Stats(int nodes, int peers) {
  }

  /**
   * Get listening port.
   *
   * @return UDP port
   */
  public int getPort() {
    return socket != null ? socket.getLocalPort() : sharedPort.localPort();
  }

  /**
   * Whether the node shares its UDP socket with uTP.
   *
   * @return true on a shared port
   */
  public boolean sharesPortWithUtp() {
    return sharedPort != null;
  }

  /** A listener rebind can replace a shared socket without changing its port number. */
  public boolean usesSharedPort(com.example.jtorrent.utp.UdpPort port) {
    return sharedPort != null && sharedPort == port;
  }

  private void sendDatagram(byte[] encoded, InetSocketAddress to) throws IOException {
    if (socket != null) {
      socket.send(new DatagramPacket(encoded, encoded.length, to));
    } else {
      sharedPort.send(encoded, to);
    }
  }

  /**
   * Get fallback bootstrap endpoints. Their names are resolved only when a bootstrap attempt needs them.
   *
   * @return list of fallback bootstrap node addresses
   */
  public static List<InetSocketAddress> getFallbackBootstrapNodes() {
    return FALLBACK_BOOTSTRAP_NODES;
  }

  /**
   * Get list of working DHT nodes from routing table.
   * Can be persisted for faster bootstrap on next launch.
   *
   * @return list of known working node addresses
   */
  public List<InetSocketAddress> getWorkingNodes() {
    List<InetSocketAddress> workingNodes = new ArrayList<>();
    for (Contact contact : routingTable.all()) {
      if (contact.address != null) {
        workingNodes.add(contact.address);
      }
    }
    return workingNodes;
  }

  /** Join using the same configuration that selected this node's routing cache. */
  public boolean bootstrapConfigured() {
    return bootstrap(configuredBootstrap == null ? List.of() : configuredBootstrap.nodes());
  }

  /** Whether this node already uses the current configuration. */
  public boolean usesBootstrapNodes(List<String> entries) {
    return configuredBootstrap != null && configuredBootstrap.matches(entries);
  }

  /**
   * Bootstrap from known DHT nodes with retry and fallback.
   * Implements Phase 1.2.2: DHT Bootstrap Failure Handling
   *
   * @param bootstrapNodes list of bootstrap node addresses
   * @return true if at least one node responded
   */
  public boolean bootstrap(List<InetSocketAddress> bootstrapNodes) {
    // (a lookup started before this returns finds its way through the nodes that answered: see awaitFirstContact)
    List<InetSocketAddress> primary = bootstrapNodes != null ? bootstrapNodes : List.of();
    List<InetSocketAddress> fallback = fallbackBootstrap;
    if (primary.isEmpty() && fallback.isEmpty()) {
      LOGGER.warn("No bootstrap nodes available");
      return false;
    }

    long[] backoffDelays = settings.bootstrapBackoffMillis();
    int maxAttempts = backoffDelays.length + 1;

    for (int attempt = 0; attempt < maxAttempts; attempt++) {
      if (!running.get() || Thread.currentThread().isInterrupted()) {
        return false;
      }
      if (attempt > 0) {
        LOGGER.info("Bootstrap attempt %d/%d", attempt + 1, maxAttempts);
        try {
          // wakes up early when the node is closed
          if (closed.await(backoffDelays[attempt - 1], TimeUnit.MILLISECONDS)) {
            return false;
          }
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          LOGGER.warn("Bootstrap interrupted");
          return false;
        }
      }

      // The caller's nodes first; the public routers only when none of them answered.
      int answered = pingAll(primary);
      if (answered == 0 && running.get() && !Thread.currentThread().isInterrupted()) {
        answered = pingAll(fallback);
      }
      if (answered > 0) {
        LOGGER.info("Bootstrap successful, %d node(s) responded", answered);
        firstContact.countDown();
        // Join: look up our own id so nodes near us learn about us and we learn about them
        lookup(nodeId, false);
        return true;
      }
    }

    LOGGER.warn("All bootstrap attempts failed. DHT will not function.");
    LOGGER.warn("Possible causes: network connectivity, firewall blocking UDP port %d", getPort());
    LOGGER.warn("You can manually add working DHT nodes via the GUI");
    return false;
  }

  private final java.util.concurrent.CountDownLatch firstContact = new java.util.concurrent.CountDownLatch(1);

  /**
   * Wait until some node has answered, so that a lookup has somewhere to start. {@link #bootstrap} goes on with a long
   * lookup of this node's own id after the first answer; a caller that wants peers need not wait for that.
   *
   * @param millis the longest to wait
   * @return true if a node has answered (now or earlier, or its address was loaded from the saved table)
   */
  public boolean awaitFirstContact(long millis) {
    if (firstContact.getCount() == 0 || !routingTable.all().isEmpty()) {
      return true;
    }
    try {
      return firstContact.await(millis, TimeUnit.MILLISECONDS) || !routingTable.all().isEmpty();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /**
   * Ask every node at once and return as soon as one has answered (the others go on answering, or timing out, in the
   * background and join the table if they do). Asking one after the other made a dead router at the front of the list
   * cost its whole timeout before the next was tried: on a cold start that was most of ten seconds without a peer.
   */
  private int pingAll(List<InetSocketAddress> nodes) {
    if (nodes.isEmpty()) {
      return 0;
    }
    java.util.concurrent.atomic.AtomicInteger answered = new java.util.concurrent.atomic.AtomicInteger();
    java.util.concurrent.atomic.AtomicInteger left = new java.util.concurrent.atomic.AtomicInteger(nodes.size());
    CompletableFuture<Void> done = new CompletableFuture<>();
    CompletableFuture<Void> allAnswered = new CompletableFuture<>();
    for (InetSocketAddress node : nodes) {
      Thread.ofVirtual().name("dht-bootstrap-ping").start(() -> {
        try {
          if (!running.get()) {
            return;
          }
          InetSocketAddress address = node.isUnresolved()
              ? new InetSocketAddress(node.getHostString(), node.getPort()) : node;
          if (!address.isUnresolved() && running.get() && ping(address)) {
            answered.incrementAndGet();
            LOGGER.info("Successfully contacted bootstrap node: %s", address);
            done.complete(null);
          }
        } finally {
          if (left.decrementAndGet() == 0) {
            done.complete(null);
            allAnswered.complete(null);
          }
        }
      });
    }
    try {
      done.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return 0;
    } catch (java.util.concurrent.ExecutionException e) {
      return 0;
    }
    if (answered.get() > 0 && left.get() > 0) {
      // the routers that are alive answer within a few hundred milliseconds: the lookup that follows starts with all of
      // them in the table instead of the one that was quickest (a table of one gave lookups that found next to nothing)
      try {
        allAnswered.get(BOOTSTRAP_GRACE_MILLIS, TimeUnit.MILLISECONDS);
      } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e) {
        // the rest were slow or dead: go on with the ones that answered
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    return answered.get();
  }

  /**
   * Find peers for an info hash: what this node stores plus an iterative get_peers lookup.
   *
   * @param infoHash 20-byte info hash
   * @return list of peer addresses
   */
  public List<InetSocketAddress> getPeers(byte[] infoHash) {
    return getPeers(infoHash, found -> {
    });
  }

  /**
   * Like {@link #getPeers(byte[])}, passing peers on as the lookup finds them instead of only at its end.
   *
   * @param infoHash 20-byte info hash
   * @param onPeers receives each batch of newly found peers while the lookup is still running
   * @return every peer found
   */
  public List<InetSocketAddress> getPeers(byte[] infoHash,
      java.util.function.Consumer<java.util.Collection<InetSocketAddress>> onPeers) {
    java.util.Set<InetSocketAddress> peers = new java.util.LinkedHashSet<>();
    List<InetSocketAddress> local = peerStorage.peers(infoHash);
    if (!local.isEmpty()) {
      peers.addAll(local);
      onPeers.accept(local);
    }
    IterativeLookup.run(nodeId, infoHash, true, routingTable.closest(infoHash, K), this::query, found -> {
      List<InetSocketAddress> fresh = found.stream().filter(peers::add).toList();
      if (!fresh.isEmpty()) {
        onPeers.accept(fresh);
      }
    });
    return new ArrayList<>(peers);
  }

  /**
   * Announce that we have a torrent: find the K closest nodes with a get_peers lookup, then send
   * each of them announce_peer with the token it handed out during that lookup.
   *
   * @param infoHash 20-byte info hash
   * @param port     our listening port
   */
  public void announcePeer(byte[] infoHash, int port) {
    IterativeLookup.Result result = lookup(infoHash, true);
    for (Contact node : result.closest()) {
      if (Thread.currentThread().isInterrupted()) {
        return;
      }
      byte[] token = result.tokens().get(node.address);
      if (token == null) {
        continue;
      }
      try {
        Map<String, Object> args = new HashMap<>();
        args.put("info_hash", infoHash);
        args.put("port", (long) port);
        args.put("token", token);
        query(node.address, "announce_peer", args).get();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      } catch (Exception e) {
        LOGGER.debug("announce_peer to %s failed: %s", node.address, e.getMessage());
      }
    }
  }

  /**
   * Publish a mutable item (BEP 44) on the nodes closest to its target.
   *
   * @param identity the publisher; its public key is the item's key
   * @param salt optional salt, at most 64 bytes
   * @param value the value, at most 1000 bytes
   * @param seq the sequence number; nodes keep the item with the highest one
   * @return how many nodes stored it
   */
  public int putMutable(com.example.jtorrent.identity.NodeIdentity identity, byte[] salt, byte[] value, long seq) {
    MutableItem item = MutableItem.sign(identity, salt, value, seq);
    if (items.put(item) != ItemStore.Outcome.STORED) {
      return 0;
    }
    IterativeLookup.Result result = itemLookup(item.target(), new java.util.ArrayList<>());
    int stored = 0;
    for (Contact node : result.closest()) {
      byte[] token = result.tokens().get(node.address);
      if (token == null) {
        continue;
      }
      Map<String, Object> args = new HashMap<>();
      args.put("k", item.key());
      args.put("seq", item.seq());
      args.put("sig", item.signature());
      args.put("token", token);
      args.put("v", item.value());
      if (item.salt().length > 0) {
        args.put("salt", item.salt());
      }
      try {
        query(node.address, "put", args).get();
        stored++;
      } catch (Exception e) {
        LOGGER.debug("put to %s failed: %s", node.address, e.getMessage());
      }
    }
    return stored;
  }

  /** A get lookup that keeps every reply, so the caller can pick the best signed item among them. */
  private IterativeLookup.Result itemLookup(byte[] target, List<Map<String, Object>> replies) {
    return IterativeLookup.run(nodeId, target, false, routingTable.closest(target, K), (to, method, args) -> {
      CompletableFuture<Map<String, Object>> future = query(to, "get", args);
      future.thenAccept(reply -> {
        synchronized (replies) {
          replies.add(reply);
        }
      });
      return future;
    });
  }

  /**
   * Look an item up: the one with the highest sequence number whose signature is valid.
   *
   * @param key the publisher's public key
   * @param salt the salt it was published with
   * @return the item, or empty when no node has one
   */
  public java.util.Optional<MutableItem> getMutable(byte[] key, byte[] salt) {
    byte[] target = new MutableItem(key, salt, new byte[0], 0, new byte[64]).target();
    List<Map<String, Object>> replies = new ArrayList<>();
    itemLookup(target, replies);
    MutableItem best = items.get(target).orElse(null);
    synchronized (replies) {
      for (Map<String, Object> reply : replies) {
        if (reply.get("v") instanceof byte[] value && reply.get("sig") instanceof byte[] signature
            && reply.get("seq") instanceof Long seq && reply.get("k") instanceof byte[] replyKey
            && java.util.Arrays.equals(replyKey, key)) {
          MutableItem candidate = new MutableItem(key, salt, value, seq, signature);
          if ((best == null || candidate.seq() > best.seq()) && candidate.verify()) {
            best = candidate;
          }
        }
      }
    }
    return java.util.Optional.ofNullable(best);
  }

  private IterativeLookup.Result lookup(byte[] target, boolean forPeers) {
    return IterativeLookup.run(nodeId, target, forPeers, routingTable.closest(target, K), this::query);
  }

  /**
   * Ping a node to check if it's alive.
   *
   * @param address node address
   * @return true if node responded
   */
  public boolean ping(InetSocketAddress address) {
    try {
      query(address, "ping", new HashMap<>()).join();
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  /**
   * Send a KRPC query. The pending request is registered before the datagram leaves, is
   * completed by {@link #handleResponse} and fails with a timeout if nobody answers.
   *
   * @param address node to ask
   * @param method  query name (ping, get_peers, ...)
   * @param args    arguments (the node id is added)
   * @return future holding the {@code r} dictionary of the response
   */
  private CompletableFuture<Map<String, Object>> query(InetSocketAddress address, String method,
      Map<String, Object> args) {
    byte[] txn = nextTransactionId();
    PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.DHT_QUERIES);
    String key = new String(txn, java.nio.charset.StandardCharsets.ISO_8859_1);
    CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
    future.orTimeout(settings.requestTimeoutMillis(), TimeUnit.MILLISECONDS);
    PendingRequest pending = new PendingRequest(address, future);
    pendingRequests.put(key, pending);
    future.whenComplete((r, t) -> pendingRequests.remove(key, pending));
    if (!running.get()) {
      future.completeExceptionally(new IOException("DHT node closed"));
      return future;
    }

    Map<String, Object> arguments = new HashMap<>(args);
    arguments.put("id", nodeId);
    Map<String, Object> message = new HashMap<>();
    message.put("t", txn);
    message.put("y", "q");
    message.put("q", method);
    message.put("a", arguments);
    try {
      byte[] encoded = BencodeParser.encode(message);
      sendDatagram(encoded, address);
    } catch (Exception e) {
      future.completeExceptionally(e);
    }
    return future;
  }

  /**
   * Send a query to a node and return the pending response (package-private test seam).
   *
   * @param address node to ask
   * @param method  query name
   * @param args    query arguments
   * @return future for the response dictionary
   */
  CompletableFuture<Map<String, Object>> queryNode(InetSocketAddress address, String method,
      Map<String, Object> args) {
    return query(address, method, args);
  }

  /**
   * Put a node in the routing table (package-private seam for tests and the join procedure).
   *
   * @param id      node id
   * @param address node address
   */
  void addNode(byte[] id, InetSocketAddress address) {
    routingTable.seen(id, address);
  }

  /**
   * Refresh buckets untouched for 15 minutes: look up a random id inside each of them.
   *
   * @return number of buckets refreshed
   */
  int refreshStaleBuckets() {
    List<Integer> stale = routingTable.staleBuckets();
    for (int bucket : stale) {
      routingTable.touchBucket(bucket);
      byte[] target = RoutingTable.randomIdInBucket(nodeId, bucket, settings.random());
      lookup(target, false);
    }
    return stale.size();
  }

  private void refreshStaleBucketsQuietly() {
    try {
      refreshStaleBuckets();
    } catch (RuntimeException e) {
      LOGGER.debug("Bucket refresh failed: %s", e.getMessage());
    }
  }

  /**
   * Peers announced to this node for an info hash.
   *
   * @param infoHash info hash
   * @return number of stored peers
   */
  int storedPeerCount(byte[] infoHash) {
    return peerStorage.peers(infoHash).size();
  }

  private byte[] nextTransactionId() {
    int value = transactionCounter.incrementAndGet();
    return new byte[] {(byte) (value >> 24), (byte) (value >> 16), (byte) (value >> 8), (byte) value};
  }

  /**
   * Receive loop for incoming DHT messages.
   */
  private void receiveLoop() {
    byte[] buffer = new byte[MAX_PACKET_SIZE];

    while (running.get()) {
      try {
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        socket.receive(packet);

        byte[] data = new byte[packet.getLength()];
        System.arraycopy(buffer, 0, data, 0, packet.getLength());

        InetSocketAddress sender = new InetSocketAddress(
            packet.getAddress(), packet.getPort());

        handleMessage(data, sender);
      } catch (IOException e) {
        if (running.get()) {
          // Only log if we're still running
          LOGGER.warn("DHT receive error: %s", e.getMessage());
        }
      }
    }
  }

  /**
   * Handle incoming DHT message.
   *
   * @param data   message data
   * @param sender sender address
   */
  @SuppressWarnings("unchecked")
  private void handleMessage(byte[] data, InetSocketAddress sender) {
    try {
      BencodeParser parser = new BencodeParser(data);
      Object parsed = parser.parse();

      if (!(parsed instanceof Map)) {
        return;
      }

      Map<String, Object> dict = (Map<String, Object>) parsed;
      Object yObj = dict.get("y");
      if (yObj == null) {
        return;
      }

      String messageType = new String((byte[]) yObj);

      switch (messageType) {
        case "q":
          handleQuery(dict, sender);
          break;
        case "r":
          handleResponse(dict, sender);
          break;
        case "e":
          handleError(dict, sender);
          break;
        default:
          break;
      }
    } catch (Exception e) {
      // Ignore malformed messages
    }
  }

  /**
   * Handle query message.
   */
  private void handleQuery(Map<String, Object> dict, InetSocketAddress sender) {
    try {
      String queryType = new String((byte[]) dict.get("q"));
      byte[] txnId = (byte[]) dict.get("t");

      switch (queryType) {
        case "ping":
          sendPingResponse(sender, txnId);
          break;
        case "get_peers":
          handleGetPeersQuery(dict, sender, txnId);
          break;
        case "announce_peer":
          handleAnnouncePeerQuery(dict, sender, txnId);
          break;
        case "find_node":
          handleFindNodeQuery(dict, sender, txnId);
          break;
        case "get":
          handleGetItemQuery(dict, sender, txnId);
          break;
        case "put":
          handlePutItemQuery(dict, sender, txnId);
          break;
        default:
          sendError(sender, txnId, 204, "Method Unknown");
          break;
      }
      // learn about the node that queried us (after answering, so the reply is not about itself)
      if (dict.get("a") instanceof Map<?, ?> args && args.get("id") instanceof byte[] id && id.length == 20) {
        routingTable.seen(id, sender);
      }
    } catch (Exception e) {
      // Ignore
    }
  }

  /**
   * Handle response message.
   */
  @SuppressWarnings("unchecked")
  private void handleResponse(Map<String, Object> dict, InetSocketAddress sender) {
    try {
      byte[] txnId = (byte[]) dict.get("t");
      Map<String, Object> response = (Map<String, Object>) dict.get("r");
      PendingRequest request = pendingRequests.get(
          new String(txnId, java.nio.charset.StandardCharsets.ISO_8859_1));
      if (request == null || response == null) {
        return;
      }
      byte[] senderId = (byte[]) response.get("id");
      if (senderId != null && senderId.length == 20) {
        routingTable.seen(senderId, sender);
      }
      request.future.complete(response);
    } catch (Exception e) {
      // malformed response
    }
  }

  /**
   * Handle error message.
   */
  private void handleError(Map<String, Object> dict, InetSocketAddress sender) {
    try {
      byte[] txnId = (byte[]) dict.get("t");
      PendingRequest request = pendingRequests.get(
          new String(txnId, java.nio.charset.StandardCharsets.ISO_8859_1));
      if (request == null) {
        return;
      }
      int code = 201;
      String message = "Generic Error";
      if (dict.get("e") instanceof List<?> error && error.size() >= 2) {
        if (error.get(0) instanceof Long c) {
          code = c.intValue();
        }
        if (error.get(1) instanceof byte[] text) {
          message = new String(text, java.nio.charset.StandardCharsets.UTF_8);
        }
      }
      LOGGER.debug("KRPC error %d from %s: %s", code, sender, message);
      request.future.completeExceptionally(new KrpcException(code, message));
    } catch (Exception e) {
      // malformed error message
    }
  }

  /**
   * Send ping response.
   */
  private void sendPingResponse(InetSocketAddress address, byte[] txnId) throws Exception {
    Map<String, Object> response = new HashMap<>();
    response.put("y", "r");
    response.put("t", txnId);
    Map<String, Object> r = new HashMap<>();
    r.put("id", nodeId);
    response.put("r", r);

    byte[] encoded = BencodeParser.encode(response);
    sendDatagram(encoded, address);
  }

  /**
   * Handle get_peers query.
   */
  @SuppressWarnings("unchecked")
  private void handleGetPeersQuery(
      Map<String, Object> dict, InetSocketAddress sender, byte[] txnId) {
    try {
      Map<String, Object> args = (Map<String, Object>) dict.get("a");
      if (!(args.get("info_hash") instanceof byte[] infoHash) || infoHash.length != 20) {
        sendError(sender, txnId, 203, "Protocol Error: invalid info hash");
        return;
      }

      Map<String, Object> response = new HashMap<>();
      response.put("y", "r");
      response.put("t", txnId);
      Map<String, Object> r = new HashMap<>();
      r.put("id", nodeId);
      r.put("token", tokenFor(sender.getAddress()));

      // Return peers if we have them
      int addressLength = sender.getAddress().getAddress().length;
      List<byte[]> values = new ArrayList<>();
      for (InetSocketAddress peer : peerStorage.peers(infoHash)) {
        byte[] address = peer.getAddress().getAddress();
        if (address.length == addressLength) {
          byte[] compact = java.util.Arrays.copyOf(address, addressLength + 2);
          compact[addressLength] = (byte) (peer.getPort() >>> 8);
          compact[addressLength + 1] = (byte) peer.getPort();
          values.add(compact);
        }
      }
      if (!values.isEmpty()) {
        r.put("values", values);
      } else {
        // No peers known: hand back the K closest nodes so the requester can keep walking
        putClosestNodes(r, infoHash);
      }

      response.put("r", r);

      byte[] encoded = BencodeParser.encode(response);
      sendDatagram(encoded, sender);
    } catch (Exception e) {
      // Ignore
    }
  }

  /**
   * Handle find_node query: answer with the K closest nodes we know.
   */
  @SuppressWarnings("unchecked")
  private void handleFindNodeQuery(
      Map<String, Object> dict, InetSocketAddress sender, byte[] txnId) {
    try {
      Map<String, Object> args = (Map<String, Object>) dict.get("a");
      Object target = args == null ? null : args.get("target");
      if (!(target instanceof byte[]) || ((byte[]) target).length != 20) {
        sendError(sender, txnId, 203, "Protocol Error: invalid target");
        return;
      }
      Map<String, Object> r = new HashMap<>();
      r.put("id", nodeId);
      putClosestNodes(r, (byte[]) target);
      Map<String, Object> response = new HashMap<>();
      response.put("y", "r");
      response.put("t", txnId);
      response.put("r", r);
      byte[] encoded = BencodeParser.encode(response);
      sendDatagram(encoded, sender);
    } catch (Exception e) {
      LOGGER.debug("Ignoring bad find_node from %s: %s", sender, e.getMessage());
    }
  }

  /** BEP 44 get: the item when we hold it, always a token and the closest nodes. */
  @SuppressWarnings("unchecked")
  private void handleGetItemQuery(Map<String, Object> dict, InetSocketAddress sender, byte[] txnId) {
    try {
      Map<String, Object> args = (Map<String, Object>) dict.get("a");
      Object target = args == null ? null : args.get("target");
      if (!(target instanceof byte[] wanted) || wanted.length != 20) {
        sendError(sender, txnId, 203, "Protocol Error: invalid target");
        return;
      }
      Map<String, Object> r = new HashMap<>();
      r.put("id", nodeId);
      r.put("token", tokenFor(sender.getAddress()));
      putClosestNodes(r, wanted);
      java.util.Optional<MutableItem> held = items.get(wanted);
      if (held.isPresent()) {
        MutableItem item = held.get();
        r.put("seq", item.seq());
        boolean readerHasIt = args.get("seq") instanceof Long known && known >= item.seq();
        if (!readerHasIt) {
          r.put("v", item.value());
          r.put("k", item.key());
          r.put("sig", item.signature());
        }
      }
      Map<String, Object> response = new HashMap<>();
      response.put("y", "r");
      response.put("t", txnId);
      response.put("r", r);
      byte[] encoded = BencodeParser.encode(response);
      sendDatagram(encoded, sender);
    } catch (Exception e) {
      LOGGER.debug("Ignoring bad get from %s: %s", sender, e.getMessage());
    }
  }

  /** BEP 44 put: needs the token we gave this address, a valid signature and a sequence number that moves forward. */
  @SuppressWarnings("unchecked")
  private void handlePutItemQuery(Map<String, Object> dict, InetSocketAddress sender, byte[] txnId) {
    try {
      Map<String, Object> args = (Map<String, Object>) dict.get("a");
      if (args == null || !(args.get("token") instanceof byte[] token) || !validToken(sender.getAddress(), token)) {
        sendError(sender, txnId, 203, "Bad Token");
        return;
      }
      if (!(args.get("k") instanceof byte[] key) || !(args.get("sig") instanceof byte[] signature)
          || !(args.get("seq") instanceof Long seq) || !(args.get("v") instanceof byte[] value)
          || args.containsKey("salt") && !(args.get("salt") instanceof byte[])) {
        sendError(sender, txnId, 203, "Protocol Error: missing or malformed field");
        return;
      }
      byte[] salt = args.get("salt") instanceof byte[] given ? given : new byte[0];
      ItemStore.Outcome outcome = items.put(new MutableItem(key, salt, value, seq, signature));
      if (outcome != ItemStore.Outcome.STORED) {
        sendError(sender, txnId, outcome.errorCode, switch (outcome) {
          case BAD_SIGNATURE -> "Invalid signature";
          case SEQUENCE_TOO_LOW -> "Sequence number less than current";
          case VALUE_TOO_BIG -> "Message (v field) too big";
          case SALT_TOO_BIG -> "Salt (salt field) too big";
          default -> "Protocol Error: bad key";
        });
        return;
      }
      Map<String, Object> r = new HashMap<>();
      r.put("id", nodeId);
      Map<String, Object> response = new HashMap<>();
      response.put("y", "r");
      response.put("t", txnId);
      response.put("r", r);
      byte[] encoded = BencodeParser.encode(response);
      sendDatagram(encoded, sender);
    } catch (Exception e) {
      LOGGER.debug("Ignoring bad put from %s: %s", sender, e.getMessage());
    }
  }

  /** Add the K closest known nodes to a reply: IPv4 in {@code nodes}, IPv6 in {@code nodes6}. */
  private void putClosestNodes(Map<String, Object> r, byte[] target) {
    List<Contact> closest = routingTable.closest(target, K);
    r.put("nodes", CompactNodes.encode4(closest));
    byte[] nodes6 = CompactNodes.encode6(closest);
    if (nodes6.length > 0) {
      r.put("nodes6", nodes6);
    }
  }

  /**
   * Handle announce_peer query: the token must be one we issued to this address.
   */
  @SuppressWarnings("unchecked")
  private void handleAnnouncePeerQuery(
      Map<String, Object> dict, InetSocketAddress sender, byte[] txnId) {
    try {
      Map<String, Object> args = (Map<String, Object>) dict.get("a");
      if (!(args.get("info_hash") instanceof byte[] infoHash) || infoHash.length != 20) {
        sendError(sender, txnId, 203, "Protocol Error: invalid info hash");
        return;
      }
      Object token = args.get("token");
      if (!(token instanceof byte[] bytes) || !validToken(sender.getAddress(), bytes)) {
        sendError(sender, txnId, 203, "Bad Token");
        return;
      }

      boolean implied = args.get("implied_port") instanceof Long flag && flag != 0;
      long port = implied ? sender.getPort() : args.get("port") instanceof Long p ? p : 0;
      if (port < 1 || port > 65535) {
        sendError(sender, txnId, 203, "Protocol Error: invalid port");
        return;
      }
      InetSocketAddress peerAddress = new InetSocketAddress(sender.getAddress(), (int) port);
      peerStorage.announce(infoHash, peerAddress);

      Map<String, Object> response = new HashMap<>();
      response.put("y", "r");
      response.put("t", txnId);
      Map<String, Object> r = new HashMap<>();
      r.put("id", nodeId);
      response.put("r", r);

      byte[] encoded = BencodeParser.encode(response);
      sendDatagram(encoded, sender);
    } catch (Exception e) {
      LOGGER.debug("Ignoring bad announce_peer from %s: %s", sender, e.getMessage());
    }
  }

  private void sendError(InetSocketAddress to, byte[] txnId, long code, String message) throws Exception {
    Map<String, Object> response = new HashMap<>();
    response.put("y", "e");
    response.put("t", txnId);
    response.put("e", List.of(code, message));
    byte[] encoded = BencodeParser.encode(response);
    sendDatagram(encoded, to);
  }

  /** Token scoped to the requester's IP and current rotating secret. */
  private synchronized byte[] tokenFor(java.net.InetAddress address) {
    rotateSecretsIfDue();
    return hashToken(address, secretCurrent);
  }

  /** Accept tokens made with the current or the previous secret (up to ten minutes old). */
  private synchronized boolean validToken(java.net.InetAddress address, byte[] token) {
    rotateSecretsIfDue();
    return java.security.MessageDigest.isEqual(token, hashToken(address, secretCurrent))
        | java.security.MessageDigest.isEqual(token, hashToken(address, secretPrevious));
  }

  private void rotateSecretsIfDue() {
    long now = settings.clock().getAsLong();
    if (now - lastSecretRotation >= 2 * TOKEN_ROTATION_MILLIS) {
      // both secrets are stale; nothing issued before can still be valid
      secretPrevious = newSecret();
      secretCurrent = newSecret();
      lastSecretRotation = now;
      return;
    }
    while (now - lastSecretRotation >= TOKEN_ROTATION_MILLIS) {
      secretPrevious = secretCurrent;
      secretCurrent = newSecret();
      lastSecretRotation += TOKEN_ROTATION_MILLIS;
    }
  }

  private byte[] newSecret() {
    byte[] secret = new byte[20];
    settings.random().nextBytes(secret);
    return secret;
  }

  private static byte[] hashToken(java.net.InetAddress address, byte[] secret) {
    // The token is opaque to every other node (BEP 5 only says to hand it back), so the algorithm is ours
    // to choose: HMAC-SHA-256 keyed with our rotating secret, cut to the 20 bytes the field usually holds.
    try {
      javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
      mac.init(new javax.crypto.spec.SecretKeySpec(secret, "HmacSHA256"));
      return java.util.Arrays.copyOf(mac.doFinal(address.getAddress()), 20);
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() {
    running.set(false);
    closed.countDown();
    cancelMaintenance.run();
    saveState();
    if (socket != null) {
      socket.close();
    } else {
      sharedPort.detachOther(sharedHandler);
    }
    for (PendingRequest pending : pendingRequests.values()) {
      pending.future.completeExceptionally(new IOException("DHT node closed"));
    }
    try {
      if (receiveThread != null) {
        receiveThread.join(1000);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Pending request tracking.
   */
  private static final class PendingRequest {
    final InetSocketAddress address;
    final CompletableFuture<Map<String, Object>> future;

    PendingRequest(InetSocketAddress address, CompletableFuture<Map<String, Object>> future) {
      this.address = address;
      this.future = future;
    }
  }
}
