package com.example.jtorrent.relay;

import com.example.jtorrent.identity.NodeIdentity;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * The relay: registers nodes that prove their NodeId, connects two of them when one asks and the other accepts, tells a
 * node its own address, and forwards opaque frames between two nodes. It stores nothing and logs no share hashes.
 *
 * <p>Every byte from the network is untrusted: frame sizes are bounded before they are read, every queue is bounded
 * and a node that does not read stalls only its own sender.
 */
public final class RelayServer implements AutoCloseable {

  private static final byte[] AUTH_PREFIX = "peernexus-relay-v1".getBytes(StandardCharsets.US_ASCII);
  private static final long HANDSHAKE_TIMEOUT_MILLIS = 10_000;
  private static final int MAX_PENDING_UPGRADES = 256;
  private static final byte[] DISCOVERY_REQUEST = "PNXD".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] DISCOVERY_REPLY = "PNXR".getBytes(StandardCharsets.US_ASCII);
  private static final int DISCOVERY_MIN_REQUEST = 32;

  private final RelayConfig config;
  private final LongSupplier millis;
  private final LongSupplier nanos;
  private final SecureRandom random = new SecureRandom();
  private final Map<ByteBuffer, Node> nodes = new ConcurrentHashMap<>();
  private final Map<Long, Session> sessions = new ConcurrentHashMap<>();
  private final AtomicInteger sessionCount = new AtomicInteger();
  private final TokenBucket globalBucket;
  private final RateLimiter registrations;
  private final RateLimiter connects;
  private final RateLimiter discovery;
  private final RoomCodes codes;
  private final ScheduledExecutorService timers = Executors.newSingleThreadScheduledExecutor(r -> {
    Thread thread = new Thread(r, "relay-timers");
    thread.setDaemon(true);
    return thread;
  });
  private final AtomicLong bytesForwarded = new AtomicLong();
  private final AtomicLong registered = new AtomicLong();
  private final AtomicLong refusedAuth = new AtomicLong();
  private final AtomicLong refusedRate = new AtomicLong();
  private final AtomicLong refusedLimit = new AtomicLong();
  private final AtomicLong sessionsOpened = new AtomicLong();
  private final AtomicInteger maxQueueDepth = new AtomicInteger();
  private volatile boolean closed;
  private ServerSocket tcp;
  private ServerSocket webSocket;
  private byte[] roomHost;

  /** Temporary listener for one local host. No tracker, metrics, UDP or raw TCP ports. */
  public void startRoomOnly(InetAddress address, byte[] host) throws IOException {
    if (!address.isSiteLocalAddress() && !address.isLoopbackAddress()) {
      throw new IOException("A local party requires a private network address");
    }
    roomHost = host.clone();
    webSocket = new ServerSocket(0, 32, address);
    Thread.ofPlatform().daemon().name("local-room-accept").start(this::webSocketAcceptLoop);
  }
  private final AtomicInteger pendingUpgrades = new AtomicInteger();
  private DatagramSocket udp;
  private HttpServer http;
  private final GuestSite guest;

  public RelayServer(RelayConfig config) {
    this(config, System::currentTimeMillis, System::nanoTime);
  }

  RelayServer(RelayConfig config, LongSupplier millis, LongSupplier nanos) {
    this.config = config;
    this.guest = new GuestSite(config.guestDirectory);
    this.millis = millis;
    this.nanos = nanos;
    this.globalBucket = new TokenBucket(config.globalBytesPerSecond, burst(config.globalBytesPerSecond), nanos);
    this.registrations = new RateLimiter(config.registrationsPerIpPerMinute, 60_000, millis);
    this.connects = new RateLimiter(config.connectsPerIpPerMinute, 60_000, millis);
    this.discovery = new RateLimiter(120, 60_000, millis);
    this.codes = new RoomCodes(10, millis);
  }

  private static long burst(long perSecond) {
    return Math.max(perSecond, 65_536);
  }

  /**
   * The bytes a node signs to prove it owns its NodeId: a fixed prefix, the challenge and the NodeId.
   *
   * @param challenge the random bytes the relay sent
   * @param nodeId the node's public key
   * @return the message
   */
  public static byte[] authMessage(byte[] challenge, byte[] nodeId) {
    return ByteBuffer.allocate(AUTH_PREFIX.length + challenge.length + nodeId.length).put(AUTH_PREFIX).put(challenge)
        .put(nodeId).array();
  }

  /**
   * Open the TCP, UDP and HTTP ports and start serving.
   *
   * @throws IOException if a port cannot be opened
   */
  public void start() throws IOException {
    try {
      open();
    } catch (IOException | RuntimeException e) {
      close();
      throw e;
    }
  }

  private void open() throws IOException {
    InetAddress bind = InetAddress.getByName(config.bindAddress);
    tcp = new ServerSocket(config.tcpPort, 256, bind);
    udp = new DatagramSocket(new InetSocketAddress(bind, config.udpPort));
    http = HttpServer.create(new InetSocketAddress(bind, config.httpPort), 16);
    http.createContext("/healthz", exchange -> respond(exchange, 200, "ok\n"));
    http.createContext("/metrics", exchange -> respond(exchange, 200, metricsText()));
    http.createContext("/turn/", this::handleAnswer);
    http.createContext("/livekit/", this::handleAnswer);
    http.createContext("/r/", this::handleAnswer);
    http.createContext("/code/", this::handleAnswer);
    http.createContext("/guest/", this::handleAnswer);
    http.start();
    if (config.webSocketPort >= 0) {
      webSocket = openWebSocketPort(bind);
      Thread.ofPlatform().daemon().name("relay-ws-accept").start(this::webSocketAcceptLoop);
    }
    Thread.ofPlatform().daemon().name("relay-accept").start(this::acceptLoop);
    Thread.ofPlatform().daemon().name("relay-udp").start(this::discoveryLoop);
  }

  public int tcpPort() {
    return tcp.getLocalPort();
  }

  /**
   * The port nodes reach the relay on over WebSocket.
   *
   * @return the port, or -1 when WebSocket is off
   */
  public int webSocketPort() {
    return webSocket == null ? -1 : webSocket.getLocalPort();
  }

  public int udpPort() {
    return udp.getLocalPort();
  }

  public int httpPort() {
    return http.getAddress().getPort();
  }

  /**
   * The most frames ever waiting in one node's outgoing queue (it never exceeds the configured bound).
   *
   * @return the high-water mark
   */
  public int maxQueueDepth() {
    return maxQueueDepth.get();
  }

  public long registrationsTotal() {
    return registered.get();
  }

  public int registeredNodes() {
    return nodes.size();
  }

  public int activeSessions() {
    return sessionCount.get();
  }

  public long bytesForwarded() {
    return bytesForwarded.get();
  }

  /** One answer to a plain GET: status, content type and body. */
  private record Answer(int status, String type, String body, String headers) {
    Answer(int status, String type, String body) {
      this(status, type, body, "");
    }
  }

  /**
   * The answers the relay gives to the engines of room members, apart from the relaying itself:
   * {@code /turn/<room>} (ICE servers with a credential for that room, when the relay has a TURN server) and
   * {@code /livekit/<room>/<node>} (the address of the LiveKit server and a token to join that room as that node,
   * when it has one).
   *
   * @return the answer, or null when the path is not one of these
   */
  private Answer answer(String path, InetAddress from) {
    if (path == null) {
      return null;
    }
    if (path.startsWith("/code/")) {
      RoomCodes.Result result = codes.handle(path, from == null ? "" : from.getHostAddress());
      return new Answer(result.status(), "text/plain", result.text());
    }
    long now = System.currentTimeMillis() / 1000;
    if (path.startsWith("/turn/")) {
      if (config.turnSecret.isEmpty() || config.turnUrls.isEmpty()) {
        return new Answer(404, "text/plain", "this relay has no TURN server\n");
      }
      TurnCredentials.Minted minted;
      try {
        minted = TurnCredentials.mint(config.turnSecret, path.substring("/turn/".length()), now, config.turnTtlSeconds);
      } catch (IllegalArgumentException e) {
        return new Answer(400, "text/plain", "not a room id\n");
      }
      java.util.Map<String, Object> server = new java.util.LinkedHashMap<>();
      server.put("urls", config.turnUrls);
      server.put("username", minted.username());
      server.put("credential", minted.credential());
      java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
      body.put("iceServers", java.util.List.of(server));
      body.put("ttl", config.turnTtlSeconds);
      return new Answer(200, "application/json", com.example.jtorrent.util.Json.write(body));
    }
    GuestSite.Page page = guest.find(path);
    if (page != null) {
      // the page is the same for every room; the room's key is in the part of the link after #, which never reaches here
      String content = page.body();
      if (page.type().startsWith("text/html") && (config.liveKitSecret.isEmpty() || config.liveKitUrl.isEmpty())) {
        content = content.replace("data-livekit=\"auto\"", "data-livekit=\"off\"");
      }
      return new Answer(200, page.type(), content, "Content-Security-Policy: " + GuestSite.POLICY
          + "\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n");
    }
    if (path.startsWith("/livekit/")) {
      if (config.liveKitSecret.isEmpty() || config.liveKitUrl.isEmpty()) {
        return new Answer(404, "text/plain", "this relay has no LiveKit server\n");
      }
      String[] parts = path.substring("/livekit/".length()).split("/", -1);
      String token;
      try {
        if (parts.length != 2) {
          throw new IllegalArgumentException("room and node needed");
        }
        token = LiveKitTokens.mint(config.liveKitKey, config.liveKitSecret, parts[0], parts[1], now,
            config.liveKitTtlSeconds);
      } catch (IllegalArgumentException e) {
        return new Answer(400, "text/plain", "not a room and a node\n");
      }
      java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
      body.put("url", config.liveKitUrl);
      body.put("token", token);
      body.put("ttl", config.liveKitTtlSeconds);
      return new Answer(200, "application/json", com.example.jtorrent.util.Json.write(body));
    }
    return null;
  }

  private void handleAnswer(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
    Answer answer = answer(exchange.getRequestURI().getPath(), exchange.getRemoteAddress().getAddress());
    if (answer == null) {
      respond(exchange, 404, "not found\n");
      return;
    }
    byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", answer.type());
    exchange.getResponseHeaders().set("Cache-Control", "no-store");
    for (String line : answer.headers().split("\r\n")) {
      int colon = line.indexOf(':');
      if (colon > 0) {
        exchange.getResponseHeaders().set(line.substring(0, colon), line.substring(colon + 1).strip());
      }
    }
    exchange.sendResponseHeaders(answer.status(), bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }

  /**
   * What a plain GET gets on the WebSocket port, as a whole HTTP response, or null when the path is not one the relay
   * answers there. The engine asks the same address it connects to, whatever the relay's HTTP port is, so both ports
   * answer.
   */
  String plainHttpAnswer(String path, InetAddress from) {
    Answer answer = answer(path, from);
    if (answer == null) {
      return null;
    }
    String reason = switch (answer.status()) {
      case 200 -> "OK";
      case 404 -> "Not Found";
      case 409 -> "Conflict";
      case 429 -> "Too Many Requests";
      case 503 -> "Service Unavailable";
      default -> "Bad Request";
    };
    return "HTTP/1.1 " + answer.status() + " " + reason + "\r\nContent-Type: " + answer.type()
        + "\r\nCache-Control: no-store\r\n" + answer.headers() + "Content-Length: " + answer.body().getBytes(StandardCharsets.UTF_8).length
        + "\r\nConnection: close\r\n\r\n" + answer.body();
  }

  private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
      throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }

  private String metricsText() {
    return "# TYPE peernexus_relay_nodes gauge\npeernexus_relay_nodes " + nodes.size() + "\n"
        + "# TYPE peernexus_relay_sessions gauge\npeernexus_relay_sessions " + sessionCount.get() + "\n"
        + "# TYPE peernexus_relay_registrations_total counter\npeernexus_relay_registrations_total "
        + registered.get() + "\n"
        + "# TYPE peernexus_relay_sessions_opened_total counter\npeernexus_relay_sessions_opened_total "
        + sessionsOpened.get() + "\n"
        + "# TYPE peernexus_relay_forwarded_bytes_total counter\npeernexus_relay_forwarded_bytes_total "
        + bytesForwarded.get() + "\n"
        + "# TYPE peernexus_relay_refused_total counter\n"
        + "peernexus_relay_refused_total{reason=\"auth\"} " + refusedAuth.get() + "\n"
        + "peernexus_relay_refused_total{reason=\"rate\"} " + refusedRate.get() + "\n"
        + "peernexus_relay_refused_total{reason=\"limit\"} " + refusedLimit.get() + "\n"
        + "# TYPE peernexus_relay_queue_depth_max gauge\npeernexus_relay_queue_depth_max " + maxQueueDepth.get()
        + "\n";
  }

  private void acceptLoop() {
    while (!closed) {
      try {
        Socket socket = tcp.accept();
        Thread.ofVirtual().name("relay-node").start(() -> serve(socket));
      } catch (IOException e) {
        return;
      }
    }
  }

  private ServerSocket openWebSocketPort(InetAddress bind) throws IOException {
    if (config.tlsKeystore == null) {
      return new ServerSocket(config.webSocketPort, 256, bind);
    }
    try {
      java.security.KeyStore store = java.security.KeyStore.getInstance("PKCS12");
      char[] password = config.tlsKeystorePassword.toCharArray();
      try (java.io.InputStream in = java.nio.file.Files.newInputStream(config.tlsKeystore)) {
        store.load(in, password);
      }
      javax.net.ssl.KeyManagerFactory keys =
          javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
      keys.init(store, password);
      javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getInstance("TLS");
      context.init(keys.getKeyManagers(), null, null);
      return context.getServerSocketFactory().createServerSocket(config.webSocketPort, 256, bind);
    } catch (java.security.GeneralSecurityException e) {
      throw new IOException("The TLS keystore " + config.tlsKeystore + " cannot be used: " + e.getMessage(), e);
    }
  }

  private void webSocketAcceptLoop() {
    while (!closed) {
      try {
        Socket socket = webSocket.accept();
        if (roomHost != null && !socket.getInetAddress().isSiteLocalAddress()
            && !socket.getInetAddress().isLoopbackAddress()) {
          closeQuietly(socket);
          continue;
        }
        Thread.ofVirtual().name("relay-ws-node").start(() -> upgradeThenServe(socket));
      } catch (IOException e) {
        return;
      }
    }
  }

  /** Finish TLS and the WebSocket upgrade within a deadline, then treat the node like any other. */
  private void upgradeThenServe(Socket raw) {
    if (pendingUpgrades.incrementAndGet() > MAX_PENDING_UPGRADES) {
      pendingUpgrades.decrementAndGet();
      closeQuietly(raw);
      return;
    }
    WebSocketSocket upgraded;
    java.util.concurrent.Future<?> deadline = later(() -> closeQuietly(raw), HANDSHAKE_TIMEOUT_MILLIS);
    try {
      raw.setSoTimeout((int) HANDSHAKE_TIMEOUT_MILLIS);
      if (raw instanceof javax.net.ssl.SSLSocket tls) {
        tls.startHandshake();
      }
      upgraded = WebSocketSocket.server(raw, config.trustForwardedFor, this::plainHttpAnswer);
    } catch (IOException e) {
      closeQuietly(raw);
      return;
    } finally {
      deadline.cancel(false);
      pendingUpgrades.decrementAndGet();
    }
    serve(upgraded);
  }

  /** Run something later; once the relay is closed there is nothing left to time, so the request is dropped. */
  private java.util.concurrent.Future<?> later(Runnable task, long delayMillis) {
    try {
      return timers.schedule(task, delayMillis, TimeUnit.MILLISECONDS);
    } catch (java.util.concurrent.RejectedExecutionException e) {
      if (!closed) {
        throw e;
      }
      return java.util.concurrent.CompletableFuture.completedFuture(null);
    }
  }

  private static void closeQuietly(Socket socket) {
    try {
      socket.close();
    } catch (IOException ignored) {
      // closing
    }
  }

  private void discoveryLoop() {
    byte[] buffer = new byte[128];
    while (!closed) {
      try {
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        udp.receive(packet);
        if (packet.getLength() < DISCOVERY_MIN_REQUEST
            || !Arrays.equals(buffer, 0, 4, DISCOVERY_REQUEST, 0, 4)
            || !discovery.tryAcquire(packet.getAddress().getHostAddress())) {
          continue;
        }
        byte[] ip = packet.getAddress().getAddress();
        byte[] reply = ByteBuffer.allocate(4 + 8 + 1 + ip.length + 2).put(DISCOVERY_REPLY).put(buffer, 4, 8)
            .put((byte) ip.length).put(ip).putShort((short) packet.getPort()).array();
        udp.send(new DatagramPacket(reply, reply.length, packet.getSocketAddress()));
      } catch (IOException e) {
        if (closed) {
          return;
        }
      }
    }
  }

  /** One registered node: its socket, a bounded queue of frames to send and the sessions it is in. */
  private final class Node {
    final byte[] nodeId;
    final Socket socket;
    final ArrayBlockingQueue<RelayFrame> queue = new ArrayBlockingQueue<>(Math.max(config.queueFrames, 1));
    final TokenBucket bucket = new TokenBucket(config.nodeBytesPerSecond, burst(config.nodeBytesPerSecond), nanos);
    final Set<Session> mySessions = ConcurrentHashMap.newKeySet();
    final String ip;
    volatile boolean open = true;

    Node(byte[] nodeId, Socket socket) {
      this.nodeId = nodeId;
      this.socket = socket;
      this.ip = socket.getInetAddress().getHostAddress();
    }

    /** Queue a frame; blocks while the queue is full, which is what stops a fast sender from outrunning a slow reader. */
    boolean send(RelayFrame frame) {
      long deadline = millis.getAsLong() + (config.idleTimeoutMillis > 0 ? config.idleTimeoutMillis : 120_000);
      try {
        while (open) {
          if (queue.offer(frame, 100, TimeUnit.MILLISECONDS)) {
            maxQueueDepth.accumulateAndGet(queue.size(), Math::max);
            return true;
          }
          if (millis.getAsLong() > deadline) {
            close();
            return false;
          }
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return false;
    }

    void writeLoop() {
      try {
        OutputStream out = new java.io.BufferedOutputStream(socket.getOutputStream());
        while (open) {
          RelayFrame frame = queue.poll(200, TimeUnit.MILLISECONDS);
          if (frame != null) {
            frame.writeTo(out);
          }
        }
      } catch (IOException | InterruptedException e) {
        close();
      }
    }

    void close() {
      open = false;
      try {
        socket.close();
      } catch (IOException ignored) {
        // closing
      }
    }
  }

  /** A connection between an initiator and a target, pending until the target accepts. */
  private static final class Session {
    final long id;
    final long requestId;
    final Node initiator;
    final Node target;
    final AtomicLong bytes = new AtomicLong();
    volatile boolean active;

    Session(long id, long requestId, Node initiator, Node target) {
      this.id = id;
      this.requestId = requestId;
      this.initiator = initiator;
      this.target = target;
    }

    Node other(Node node) {
      return node == initiator ? target : initiator;
    }
  }

  /**
   * Sends the reason, half-closes and drains a bounded amount of what the peer already sent. Closing a socket
   * that still holds unread bytes makes some stacks (Windows) reset the connection, which would discard the
   * reason before the peer can read it.
   */
  private static void refuse(Socket socket, DataInputStream in, RelayFrame reason) throws IOException {
    reason.writeTo(socket.getOutputStream());
    socket.getOutputStream().flush();
    socket.shutdownOutput();
    socket.setSoTimeout(1000);
    byte[] sink = new byte[4096];
    long drained = 0;
    try {
      int n;
      while (drained < 1_000_000 && (n = in.read(sink)) >= 0) {
        drained += n;
      }
    } catch (IOException ignored) {
      // the peer is gone or silent; the reason has been sent either way
    }
  }

  private void serve(Socket socket) {
    Node node = null;
    try {
      socket.setTcpNoDelay(true);
      socket.setSoTimeout((int) HANDSHAKE_TIMEOUT_MILLIS);
      OutputStream out = socket.getOutputStream();
      DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
      String ip = socket.getInetAddress().getHostAddress();
      if (!registrations.tryAcquire(ip)) {
        refusedRate.incrementAndGet();
        refuse(socket, in, RelayFrame.error(RelayFrame.ERR_RATE_LIMITED, "too many registrations"));
        return;
      }
      RelayFrame hello = RelayFrame.readFrom(in);
      if (hello.type() != RelayFrame.HELLO || hello.payload().length != 33
          || hello.payload()[0] != RelayFrame.VERSION) {
        refuse(socket, in, RelayFrame.error(RelayFrame.ERR_BAD_FRAME, "expected hello"));
        return;
      }
      byte[] nodeId = Arrays.copyOfRange(hello.payload(), 1, 33);
      byte[] challenge = new byte[32];
      random.nextBytes(challenge);
      new RelayFrame(RelayFrame.CHALLENGE, challenge).writeTo(out);
      RelayFrame auth = RelayFrame.readFrom(in);
      if (auth.type() != RelayFrame.AUTH || auth.payload().length != 64
          || !NodeIdentity.verify(nodeId, authMessage(challenge, nodeId), auth.payload())) {
        refusedAuth.incrementAndGet();
        refuse(socket, in, RelayFrame.error(RelayFrame.ERR_AUTH, "authentication failed"));
        return;
      }
      node = new Node(nodeId, socket);
      Node previous = nodes.put(ByteBuffer.wrap(nodeId), node);
      if (previous != null) {
        previous.close();
      }
      registered.incrementAndGet();
      Node registeredNode = node;
      Thread.ofVirtual().name("relay-writer").start(registeredNode::writeLoop);
      byte[] address = socket.getInetAddress().getAddress();
      node.send(new RelayFrame(RelayFrame.WELCOME, ByteBuffer.allocate(1 + address.length + 2)
          .put((byte) address.length).put(address).putShort((short) socket.getPort()).array()));
      socket.setSoTimeout((int) Math.max(config.idleTimeoutMillis, 0));
      while (node.open && !closed) {
        handle(node, RelayFrame.readFrom(in));
      }
    } catch (SocketTimeoutException e) {
      if (node != null) {
        node.send(RelayFrame.error(RelayFrame.ERR_IDLE, "idle"));
      }
    } catch (IOException e) {
      // the node went away or sent something unreadable: either way its connection ends here
    } finally {
      if (node != null) {
        nodes.remove(ByteBuffer.wrap(node.nodeId), node);
        for (Session session : node.mySessions.toArray(new Session[0])) {
          endSession(session, node, null);
        }
        // give the writer a moment to flush a final error frame
        Node last = node;
        later(last::close, 300);
      } else {
        try {
          socket.close();
        } catch (IOException ignored) {
          // closing
        }
      }
    }
  }

  private void handle(Node node, RelayFrame frame) throws IOException {
    switch (frame.type()) {
      case RelayFrame.CONNECT -> connect(node, frame);
      case RelayFrame.ACCEPT -> answer(node, frame, true);
      case RelayFrame.REJECT -> answer(node, frame, false);
      case RelayFrame.DATA -> forward(node, frame);
      case RelayFrame.CLOSE -> {
        Session session = frame.payload().length >= 8 ? sessions.get(frame.sessionId()) : null;
        if (session != null && (session.initiator == node || session.target == node)) {
          endSession(session, node, new RelayFrame(RelayFrame.CLOSE, frame.payload()));
        }
      }
      case RelayFrame.PING -> node.send(new RelayFrame(RelayFrame.PONG, new byte[0]));
      case RelayFrame.PONG -> { }
      default -> {
        node.send(RelayFrame.error(RelayFrame.ERR_BAD_FRAME, "unexpected frame"));
        node.close();
      }
    }
  }

  private void connect(Node node, RelayFrame frame) {
    if (frame.payload().length != 72) {
      node.send(RelayFrame.error(RelayFrame.ERR_BAD_FRAME, "bad connect"));
      return;
    }
    ByteBuffer body = ByteBuffer.wrap(frame.payload());
    byte[] targetId = new byte[32];
    byte[] tag = new byte[32];
    body.get(targetId);
    body.get(tag);
    long requestId = body.getLong();
    if (!connects.tryAcquire(node.ip)) {
      refusedRate.incrementAndGet();
      node.send(RelayFrame.error(RelayFrame.ERR_RATE_LIMITED, requestId, "too many requests"));
      return;
    }
    if (node.mySessions.size() >= config.maxSessionsPerNode || sessionCount.get() >= config.maxSessionsGlobal) {
      refusedLimit.incrementAndGet();
      node.send(RelayFrame.error(RelayFrame.ERR_LIMIT, requestId, "session limit reached"));
      return;
    }
    if (roomHost != null && (!Arrays.equals(targetId, roomHost)
        || !com.example.jtorrent.room.RoomTransport.isRoomTag(tag))) {
      node.send(RelayFrame.error(RelayFrame.ERR_UNAVAILABLE, requestId, "unavailable"));
      return;
    }
    Node target = nodes.get(ByteBuffer.wrap(targetId));
    // an unknown node, an offline node and a node that has too many sessions all look the same to the asker
    if (target == null || target == node || !target.open
        || target.mySessions.size() >= config.maxSessionsPerNode) {
      node.send(RelayFrame.error(RelayFrame.ERR_UNAVAILABLE, requestId, "unavailable"));
      return;
    }
    long id;
    do {
      id = random.nextLong();
    } while (id == 0 || sessions.containsKey(id));
    Session session = new Session(id, requestId, node, target);
    sessions.put(id, session);
    sessionCount.incrementAndGet();
    node.mySessions.add(session);
    target.mySessions.add(session);
    ByteBuffer incoming = ByteBuffer.allocate(72).put(node.nodeId).put(tag).putLong(id);
    if (!target.send(new RelayFrame(RelayFrame.INCOMING, incoming.array()))) {
      endSession(session, null, null);
      node.send(RelayFrame.error(RelayFrame.ERR_UNAVAILABLE, requestId, "unavailable"));
      return;
    }
    later(() -> {
      if (!session.active && sessions.containsKey(session.id)) {
        endSession(session, null, null);
        node.send(RelayFrame.error(RelayFrame.ERR_UNAVAILABLE, requestId, "unavailable"));
      }
    }, config.pendingConnectMillis);
  }

  private void answer(Node node, RelayFrame frame, boolean accept) {
    Session session = frame.payload().length >= 8 ? sessions.get(frame.sessionId()) : null;
    if (session == null || session.target != node || session.active) {
      return;
    }
    if (!accept) {
      endSession(session, null, null);
      session.initiator.send(RelayFrame.error(RelayFrame.ERR_UNAVAILABLE, session.requestId, "unavailable"));
      return;
    }
    session.active = true;
    sessionsOpened.incrementAndGet();
    session.initiator.send(RelayFrame.forSession(RelayFrame.SESSION, session.id,
        ByteBuffer.allocate(8).putLong(session.requestId).array()));
    session.target.send(RelayFrame.forSession(RelayFrame.SESSION, session.id, ByteBuffer.allocate(8).array()));
  }

  private void forward(Node node, RelayFrame frame) {
    Session session = frame.payload().length >= 8 ? sessions.get(frame.sessionId()) : null;
    if (session == null || !session.active || (session.initiator != node && session.target != node)) {
      node.send(RelayFrame.error(RelayFrame.ERR_SESSION_CLOSED, "no such session"));
      return;
    }
    int length = frame.payload().length - 8;
    if (config.sessionByteCap > 0 && session.bytes.addAndGet(length) > config.sessionByteCap) {
      Node other = session.other(node);
      endSession(session, null, null);
      RelayFrame cap = RelayFrame.error(RelayFrame.ERR_SESSION_CLOSED, "byte cap reached");
      node.send(cap);
      other.send(cap);
      return;
    }
    long wait = Math.max(node.bucket.take(length), globalBucket.take(length));
    if (wait > 0) {
      java.util.concurrent.locks.LockSupport.parkNanos(wait);
    }
    bytesForwarded.addAndGet(length);
    if (!session.other(node).send(frame)) {
      endSession(session, null, null);
    }
  }

  private void endSession(Session session, Node closer, RelayFrame notice) {
    if (sessions.remove(session.id, session)) {
      sessionCount.decrementAndGet();
      session.initiator.mySessions.remove(session);
      session.target.mySessions.remove(session);
      RelayFrame close = notice != null ? notice
          : new RelayFrame(RelayFrame.CLOSE, ByteBuffer.allocate(8).putLong(session.id).array());
      for (Node side : new Node[] {session.initiator, session.target}) {
        if (side != closer && side.open) {
          side.queue.offer(close);
        }
      }
    }
  }

  /** Tell every node to look for another relay, then stop. */
  public void shutdownGracefully() {
    for (Node node : nodes.values()) {
      node.queue.offer(new RelayFrame(RelayFrame.SHUTDOWN, new byte[0]));
    }
    try {
      TimeUnit.MILLISECONDS.sleep(300);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    close();
  }

  @Override
  public void close() {
    closed = true;
    try {
      if (tcp != null) {
        tcp.close();
      }
      if (webSocket != null) {
        webSocket.close();
      }
    } catch (IOException ignored) {
      // closing
    }
    if (udp != null) {
      udp.close();
    }
    if (http != null) {
      http.stop(0);
    }
    for (Node node : nodes.values()) {
      node.close();
    }
    timers.shutdownNow();
  }
}
