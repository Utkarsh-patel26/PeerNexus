package com.example.jtorrent.relay;

import com.example.jtorrent.identity.NodeIdentity;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/** A node's one connection to its home relay: it registers, asks for connections and receives them. */
public final class RelayClient implements AutoCloseable {

  /** Called for connect requests from other nodes. */
  public interface Incoming {
    /**
     * Decide on a request. The relay never says which share it is about beyond the opaque tag the asker chose.
     *
     * @param fromNodeId who asks
     * @param tag the asker's opaque 32 bytes
     * @return true to accept
     */
    boolean accept(byte[] fromNodeId, byte[] tag);

    /**
     * A session that was accepted is open.
     *
     * @param session the session
     * @param fromNodeId who asked
     * @param tag the asker's tag
     */
    void opened(RelaySession session, byte[] fromNodeId, byte[] tag);
  }

  private static final int CONNECT_TIMEOUT_MILLIS = 5000;
  private static final int HANDSHAKE_TIMEOUT_MILLIS = 10_000;
  private static final long KEEPALIVE_MILLIS = 15_000;

  private final Socket socket;
  private final OutputStream out;
  private final Incoming incoming;
  private final InetSocketAddress observed;
  private final Map<Long, CompletableFuture<RelaySession>> pending = new ConcurrentHashMap<>();
  private final Map<Long, RelaySession> sessions = new ConcurrentHashMap<>();
  private final Map<Long, byte[][]> incomingInfo = new ConcurrentHashMap<>();
  private final CopyOnWriteArrayList<Runnable> shutdownListeners = new CopyOnWriteArrayList<>();
  private final CopyOnWriteArrayList<Runnable> disconnectListeners = new CopyOnWriteArrayList<>();
  private final AtomicLong requests = new AtomicLong();
  private volatile boolean connected = true;

  private RelayClient(Socket socket, OutputStream out, Incoming incoming, InetSocketAddress observed) {
    this.socket = socket;
    this.out = out;
    this.incoming = incoming;
    this.observed = observed;
  }

  /**
   * Connect to a relay and register.
   *
   * @param relay the relay's TCP address
   * @param identity this node's keys
   * @param incoming what to do with requests from other nodes
   * @return the connected client
   * @throws IOException if the relay cannot be reached or refuses (a {@link RelayException} for a refusal)
   */
  public static RelayClient connect(InetSocketAddress relay, NodeIdentity identity, Incoming incoming)
      throws IOException {
    Socket socket = new Socket();
    try {
      socket.connect(relay, CONNECT_TIMEOUT_MILLIS);
    } catch (IOException e) {
      socket.close();
      throw e;
    }
    return over(socket, identity, incoming);
  }

  /**
   * Register over a socket that is already connected (plain TCP or WebSocket); closes it on failure.
   *
   * @param socket the connected socket
   * @param identity this node's keys
   * @param incoming what to do with requests from other nodes
   * @return the connected client
   * @throws IOException if the relay refuses or answers badly
   */
  static RelayClient over(Socket socket, NodeIdentity identity, Incoming incoming) throws IOException {
    try {
      socket.setTcpNoDelay(true);
      socket.setSoTimeout(HANDSHAKE_TIMEOUT_MILLIS);
      OutputStream out = new BufferedOutputStream(socket.getOutputStream());
      DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
      new RelayFrame(RelayFrame.HELLO, ByteBuffer.allocate(33).put((byte) RelayFrame.VERSION).put(identity.nodeId())
          .array()).writeTo(out);
      RelayFrame challenge = expect(in, RelayFrame.CHALLENGE);
      new RelayFrame(RelayFrame.AUTH, identity.sign(RelayServer.authMessage(challenge.payload(), identity.nodeId())))
          .writeTo(out);
      RelayFrame welcome = expect(in, RelayFrame.WELCOME);
      ByteBuffer body = ByteBuffer.wrap(welcome.payload());
      byte[] address = new byte[body.get() & 0xFF];
      body.get(address);
      InetSocketAddress observed = new InetSocketAddress(InetAddress.getByAddress(address), body.getShort() & 0xFFFF);
      socket.setSoTimeout(0);
      RelayClient client = new RelayClient(socket, out, incoming, observed);
      Thread.ofPlatform().daemon().name("relay-client-reader").start(() -> client.readLoop(in));
      Thread.ofPlatform().daemon().name("relay-client-keepalive").start(client::keepAliveLoop);
      return client;
    } catch (IOException | RuntimeException e) {
      socket.close();
      throw e instanceof IOException io ? io : new IOException("The relay answered badly: " + e.getMessage(), e);
    }
  }

  /**
   * Connect to a relay over whichever transport its address names.
   *
   * @param relay the relay's address
   * @param identity this node's keys
   * @param incoming what to do with requests from other nodes
   * @param tls how to check a wss:// certificate, or null for the JVM's own trusted roots
   * @return the connected client
   * @throws IOException if the relay cannot be reached or refuses
   */
  public static RelayClient connect(RelayEndpoint relay, NodeIdentity identity, Incoming incoming,
      javax.net.ssl.SSLContext tls) throws IOException {
    if (!relay.isWebSocket()) {
      return over(com.example.jtorrent.net.HappyEyeballs.connect(relay.host(), relay.port(), CONNECT_TIMEOUT_MILLIS),
          identity, incoming);
    }
    // a name with IPv6 and IPv4 addresses: the IPv4 one is tried beside a silent IPv6 one after a moment (RFC 8305)
    Socket socket = com.example.jtorrent.net.HappyEyeballs.connect(relay.host(), relay.port(), CONNECT_TIMEOUT_MILLIS);
    try {
      socket.setSoTimeout(HANDSHAKE_TIMEOUT_MILLIS);
      Socket carrier = socket;
      if (relay.scheme().equals("wss")) {
        javax.net.ssl.SSLContext context = tls != null ? tls : javax.net.ssl.SSLContext.getDefault();
        javax.net.ssl.SSLSocket secure = (javax.net.ssl.SSLSocket) context.getSocketFactory().createSocket(socket,
            relay.host(), relay.port(), true);
        javax.net.ssl.SSLParameters parameters = secure.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        secure.setSSLParameters(parameters);
        secure.startHandshake();
        carrier = secure;
      }
      return over(WebSocketSocket.client(carrier, relay.host(), relay.path(), java.util.Map.of()), identity,
          incoming);
    } catch (IOException | java.security.NoSuchAlgorithmException e) {
      socket.close();
      throw e instanceof IOException io ? io : new IOException(e.getMessage(), e);
    }
  }

  private static RelayFrame expect(DataInputStream in, int type) throws IOException {
    RelayFrame frame = RelayFrame.readFrom(in);
    if (frame.type() == RelayFrame.ERROR) {
      throw new RelayException(frame.payload()[0], frame.errorMessage());
    }
    if (frame.type() != type) {
      throw new IOException("The relay sent frame " + frame.type() + " where " + type + " was expected");
    }
    return frame;
  }

  /**
   * The address the relay saw this connection come from: this node's public address as the relay sees it.
   *
   * @return the observed address
   */
  public InetSocketAddress observedAddress() {
    return observed;
  }

  /** @return this computer's own address on the connection to the relay */
  public InetAddress localAddress() {
    return socket.getLocalAddress();
  }

  /**
   * Ask the relay to connect this node to another.
   *
   * @param targetNodeId the node to reach
   * @param tag 32 opaque bytes the target sees (for example a salted hash of the share)
   * @param timeout how long to wait for the target to accept
   * @return the open session
   * @throws RelayException if the relay refuses; "unavailable" is the same for an unknown, offline or refusing node
   * @throws IOException if the connection fails
   */
  public RelaySession open(byte[] targetNodeId, byte[] tag, Duration timeout) throws IOException {
    if (targetNodeId.length != 32 || tag.length != 32) {
      throw new IllegalArgumentException("A NodeId and a tag are 32 bytes each");
    }
    long requestId = requests.incrementAndGet();
    CompletableFuture<RelaySession> future = new CompletableFuture<>();
    pending.put(requestId, future);
    try {
      write(new RelayFrame(RelayFrame.CONNECT, ByteBuffer.allocate(72).put(targetNodeId).put(tag).putLong(requestId)
          .array()));
      return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof IOException io) {
        throw io;
      }
      throw new IOException(e.getCause());
    } catch (TimeoutException e) {
      throw new RelayException(RelayFrame.ERR_UNAVAILABLE, "unavailable");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted", e);
    } finally {
      pending.remove(requestId);
    }
  }

  /**
   * Run something when the relay says it is going away (the caller should connect to another relay).
   *
   * @param listener what to run
   */
  public void onShutdown(Runnable listener) {
    shutdownListeners.add(listener);
  }

  /**
   * Run something when the connection to the relay ends for any reason, including a requested shutdown.
   *
   * @param listener what to run
   */
  public void onDisconnect(Runnable listener) {
    disconnectListeners.add(listener);
    if (!connected) {
      listener.run();
    }
  }

  public boolean isConnected() {
    return connected;
  }

  void write(RelayFrame frame) throws RelayException {
    try {
      synchronized (out) {
        frame.writeTo(out);
      }
    } catch (IOException e) {
      disconnect(e);
      throw new RelayException(RelayFrame.ERR_SESSION_CLOSED, "the relay connection is gone");
    }
  }

  void closeSession(long id) {
    sessions.remove(id);
    try {
      write(new RelayFrame(RelayFrame.CLOSE, ByteBuffer.allocate(8).putLong(id).array()));
    } catch (RelayException ignored) {
      // already gone
    }
  }

  private void keepAliveLoop() {
    try {
      while (connected) {
        TimeUnit.MILLISECONDS.sleep(KEEPALIVE_MILLIS);
        write(new RelayFrame(RelayFrame.PING, new byte[0]));
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (RelayException e) {
      // the read loop reports it
    }
  }

  private void readLoop(DataInputStream in) {
    try {
      while (connected) {
        handle(RelayFrame.readFrom(in));
      }
    } catch (IOException | InterruptedException e) {
      disconnect(e);
    }
  }

  private void handle(RelayFrame frame) throws IOException, InterruptedException {
    switch (frame.type()) {
      case RelayFrame.INCOMING -> {
        ByteBuffer body = ByteBuffer.wrap(frame.payload());
        byte[] from = new byte[32];
        byte[] tag = new byte[32];
        body.get(from);
        body.get(tag);
        long id = body.getLong();
        boolean accept = incoming.accept(from, tag);
        if (accept) {
          incomingInfo.put(id, new byte[][] {from, tag});
        }
        write(RelayFrame.forSession(accept ? RelayFrame.ACCEPT : RelayFrame.REJECT, id, new byte[0]));
      }
      case RelayFrame.SESSION -> {
        long id = frame.sessionId();
        long requestId = ByteBuffer.wrap(frame.payload(), 8, 8).getLong();
        RelaySession session = new RelaySession(this, id);
        sessions.put(id, session);
        if (requestId != 0) {
          CompletableFuture<RelaySession> future = pending.get(requestId);
          if (future != null) {
            future.complete(session);
          } else {
            session.close();
          }
        } else {
          byte[][] info = incomingInfo.remove(id);
          if (info != null) {
            incoming.opened(session, info[0], info[1]);
          } else {
            session.close();
          }
        }
      }
      case RelayFrame.DATA -> {
        RelaySession session = sessions.get(frame.sessionId());
        if (session != null) {
          session.deliver(frame.afterSessionId());
        }
      }
      case RelayFrame.CLOSE -> {
        RelaySession session = sessions.remove(frame.sessionId());
        if (session != null) {
          session.endedBy(new RelayException(RelayFrame.ERR_SESSION_CLOSED, "the other node closed the session"));
        }
      }
      case RelayFrame.ERROR -> {
        RelayException error = new RelayException(frame.payload()[0], frame.errorMessage());
        CompletableFuture<RelaySession> future = pending.get(frame.errorRequestId());
        if (future != null) {
          future.completeExceptionally(error);
        } else if (frame.payload()[0] == RelayFrame.ERR_SESSION_CLOSED) {
          sessions.values().forEach(session -> session.endedBy(error));
          sessions.clear();
        }
      }
      case RelayFrame.PING -> write(new RelayFrame(RelayFrame.PONG, new byte[0]));
      case RelayFrame.SHUTDOWN -> {
        shutdownListeners.forEach(Runnable::run);
        disconnect(new RelayException(RelayFrame.ERR_SESSION_CLOSED, "the relay is shutting down"));
      }
      default -> { }
    }
  }

  private void disconnect(Exception why) {
    if (!connected) {
      return;
    }
    connected = false;
    RelayException reason = why instanceof RelayException r ? r
        : new RelayException(RelayFrame.ERR_SESSION_CLOSED, "the relay connection ended");
    pending.values().forEach(future -> future.completeExceptionally(reason));
    sessions.values().forEach(session -> session.endedBy(reason));
    sessions.clear();
    try {
      socket.close();
    } catch (IOException ignored) {
      // closing
    }
    disconnectListeners.forEach(Runnable::run);
  }

  /**
   * Ask a relay's UDP port which address and port a datagram from this machine arrives from.
   *
   * @param relayUdp the relay's UDP address
   * @param timeout how long to wait
   * @return the observed address
   * @throws IOException if the relay does not answer or answers badly
   */
  public static InetSocketAddress observedUdpAddress(InetSocketAddress relayUdp, Duration timeout)
      throws IOException {
    byte[] nonce = new byte[8];
    new java.security.SecureRandom().nextBytes(nonce);
    byte[] request = new byte[32];
    System.arraycopy("PNXD".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, request, 0, 4);
    System.arraycopy(nonce, 0, request, 4, 8);
    try (java.net.DatagramSocket socket = new java.net.DatagramSocket()) {
      socket.setSoTimeout((int) timeout.toMillis());
      socket.send(new java.net.DatagramPacket(request, request.length, relayUdp));
      byte[] buffer = new byte[64];
      java.net.DatagramPacket reply = new java.net.DatagramPacket(buffer, buffer.length);
      socket.receive(reply);
      ByteBuffer body = ByteBuffer.wrap(buffer, 0, reply.getLength());
      byte[] magic = new byte[4];
      byte[] echoed = new byte[8];
      body.get(magic);
      body.get(echoed);
      if (!Arrays.equals(magic, "PNXR".getBytes(java.nio.charset.StandardCharsets.US_ASCII))
          || !Arrays.equals(echoed, nonce)) {
        throw new IOException("The relay's UDP answer does not match the request");
      }
      int length = body.get() & 0xFF;
      if (length != 4 && length != 16) {
        throw new IOException("The relay's UDP answer has a bad address");
      }
      byte[] address = new byte[length];
      body.get(address);
      return new InetSocketAddress(InetAddress.getByAddress(address), body.getShort() & 0xFFFF);
    }
  }

  @Override
  public void close() {
    disconnect(new RelayException(RelayFrame.ERR_SESSION_CLOSED, "closed"));
  }
}
