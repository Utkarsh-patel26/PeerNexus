package com.example.jtorrent.core;

import com.example.jtorrent.encryption.EncryptionMode;
import com.example.jtorrent.encryption.MseHandshake;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.scheduler.PeerConnectionManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * One listening socket for every torrent of an application. A connection is refused if its address is banned, then its
 * BitTorrent handshake is read, the session of that info hash is looked up, the connection limits are checked and the
 * socket is handed to that session. Anything else is closed.
 */
public final class InboundListener implements AutoCloseable {

  private static final Logger logger = Logger.getLogger(InboundListener.class);
  private static final int HANDSHAKE_SIZE = 68;
  private static final String PROTOCOL = "BitTorrent protocol";
  private static final int HANDSHAKE_TIMEOUT_MS = 30_000;
  private static final int MAX_PENDING_HANDSHAKES = 64;

  private final ServerSocket server;
  private final Predicate<InetAddress> banned;
  private final Function<byte[], TorrentSession> sessions;
  private final PeerConnectionManager limits;
  private final Supplier<EncryptionMode> encryption;
  private final Supplier<com.example.jtorrent.identity.NodeIdentity> identity;
  private final Supplier<Collection<byte[]>> servedHashes;
  private final ExecutorService handlers = Executors.newCachedThreadPool(r -> {
    Thread thread = new Thread(r, "Inbound-Peer");
    thread.setDaemon(true);
    return thread;
  });
  private final LinkedHashMap<Socket, Long> pending = new LinkedHashMap<>();
  private final int pendingLimit;
  private final int handshakeTimeoutMillis;
  private volatile boolean open = true;

  /**
   * Start listening.
   *
   * @param port TCP port to listen on
   * @param banned says whether an address is banned (checked before anything is read)
   * @param sessions finds the running session of an info hash, or null
   * @param limits connection limits shared by all torrents
   * @param encryption how encrypted and plaintext peers are treated (read for every connection)
   * @param servedHashes info hashes of the torrents an encrypted peer may be asking for
   * @throws IOException if the port cannot be bound
   */
  public InboundListener(int port, Predicate<InetAddress> banned, Function<byte[], TorrentSession> sessions,
      PeerConnectionManager limits, Supplier<EncryptionMode> encryption, Supplier<Collection<byte[]>> servedHashes)
      throws IOException {
    this(port, banned, sessions, limits, encryption, servedHashes, () -> null);
  }

  /**
   * Start listening, answering PeerNexus nodes over the Noise channel as well as BitTorrent peers in plaintext or MSE.
   *
   * @param port TCP port to listen on
   * @param banned says whether an address is banned (checked before anything is read)
   * @param sessions finds the running session of an info hash, or null
   * @param limits connection limits shared by all torrents
   * @param encryption how encrypted and plaintext peers are treated (read for every connection)
   * @param servedHashes info hashes of the torrents an encrypted peer may be asking for
   * @param identity this node, for the Noise handshake (null refuses Noise connections)
   * @throws IOException if the port cannot be bound
   */
  public InboundListener(int port, Predicate<InetAddress> banned, Function<byte[], TorrentSession> sessions,
      PeerConnectionManager limits, Supplier<EncryptionMode> encryption, Supplier<Collection<byte[]>> servedHashes,
      Supplier<com.example.jtorrent.identity.NodeIdentity> identity) throws IOException {
    this(port, banned, sessions, limits, encryption, servedHashes, identity, MAX_PENDING_HANDSHAKES,
        HANDSHAKE_TIMEOUT_MS, null);
  }

  static InetAddress bindAddress(String setting) throws IOException {
    InetAddress address = IPBanlistManager.literal(setting);
    if (address == null) {
      throw new IOException("listenAddress must be a local IPv4 or IPv6 address");
    }
    return address;
  }

  InetAddress localAddress() {
    return server.getInetAddress();
  }

  InboundListener(InetAddress bind, int port, Predicate<InetAddress> banned, Function<byte[], TorrentSession> sessions,
      PeerConnectionManager limits, Supplier<EncryptionMode> encryption, Supplier<Collection<byte[]>> servedHashes,
      Supplier<com.example.jtorrent.identity.NodeIdentity> identity) throws IOException {
    this(port, banned, sessions, limits, encryption, servedHashes, identity, MAX_PENDING_HANDSHAKES,
        HANDSHAKE_TIMEOUT_MS, bind);
  }

  InboundListener(int port, Predicate<InetAddress> banned, Function<byte[], TorrentSession> sessions,
      PeerConnectionManager limits, Supplier<EncryptionMode> encryption, Supplier<Collection<byte[]>> servedHashes,
      Supplier<com.example.jtorrent.identity.NodeIdentity> identity, int pendingLimit, int handshakeTimeoutMillis,
      InetAddress bind)
      throws IOException {
    this.identity = identity;
    this.encryption = encryption;
    this.servedHashes = servedHashes;
    this.banned = banned;
    this.sessions = sessions;
    this.limits = limits;
    this.pendingLimit = pendingLimit;
    this.handshakeTimeoutMillis = handshakeTimeoutMillis;
    this.server = new ServerSocket(port, 50, bind);
    this.server.setSoTimeout(Math.min(1000, handshakeTimeoutMillis));
    Thread.ofPlatform().daemon().name("Inbound-Peer-Listener").start(this::acceptLoop);
    logger.info("Listening for incoming peer connections on port %d", server.getLocalPort());
  }

  /**
   * The port in use.
   *
   * @return local port
   */
  public int getPort() {
    return server.getLocalPort();
  }

  /**
   * Serve a connection accepted elsewhere (uTP, on the UDP port) exactly like one accepted on the TCP port.
   *
   * @param socket the accepted connection
   */
  public void serveAccepted(Socket socket) {
    synchronized (pending) {
      if (pending.containsKey(socket)) {
        return;
      }
      if (open && pending.size() < pendingLimit) {
        pending.put(socket, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(handshakeTimeoutMillis));
        handlers.execute(() -> serve(socket));
        return;
      }
    }
    closeSocket(socket);
  }

  private Long releasePending(Socket socket) {
    synchronized (pending) {
      return pending.remove(socket);
    }
  }

  private void expireHandshakes() {
    long now = System.nanoTime();
    while (true) {
      Socket expired;
      synchronized (pending) {
        var oldest = pending.firstEntry();
        if (oldest == null || now - oldest.getValue() < 0) {
          return;
        }
        expired = oldest.getKey();
        pending.remove(expired);
      }
      closeSocket(expired);
    }
  }

  private void acceptLoop() {
    while (open) {
      expireHandshakes();
      try {
        serveAccepted(server.accept());
      } catch (SocketTimeoutException e) {
        // look at the open flag again
      } catch (IOException e) {
        if (open) {
          logger.warn("Error accepting a connection: %s", e.getMessage());
        }
      }
    }
  }

  private void serve(Socket socket) {
    InetSocketAddress remote = (InetSocketAddress) socket.getRemoteSocketAddress();
    boolean handedOver = false;
    try {
      if (remote != null && banned.test(remote.getAddress())) {
        logger.info("Refusing incoming connection from banned address %s", remote);
        return;
      }
      socket.setSoTimeout(handshakeTimeoutMillis);
      InputStream in = socket.getInputStream();
      OutputStream out = socket.getOutputStream();
      boolean encrypted = false;
      EncryptionMode mode = encryption.get();
      byte[] first = readUpTo(in, 20);
      byte[] handshake;
      if (first == null) {
        return;
      }
      if (com.example.jtorrent.noise.NoiseChannel.startsLikeNoise(first)) {
        com.example.jtorrent.identity.NodeIdentity me = identity.get();
        if (me == null) {
          logger.debug("Closing %s: no identity to answer an encrypted PeerNexus connection with", remote);
          return;
        }
        com.example.jtorrent.noise.NoiseChannel.Channel channel;
        try {
          channel = com.example.jtorrent.noise.NoiseChannel.respond(in, out, first, me,
              com.example.jtorrent.noise.NoiseChannel.Options.defaults());
        } catch (IOException e) {
          logger.debug("Closing %s: Noise handshake failed: %s", remote, e.getMessage());
          return;
        }
        in = channel.in();
        out = channel.out();
        encrypted = true;
        byte[] firstDecrypted = readUpTo(in, 20);
        if (firstDecrypted == null) {
          return;
        }
        handshake = readHandshake(in, firstDecrypted);
      } else if (startsLikeBitTorrent(first)) {
        if (mode == EncryptionMode.FORCED) {
          logger.info("Refusing plaintext connection from %s: encryption is forced", remote);
          return;
        }
        handshake = readHandshake(in, first);
      } else if (mode != EncryptionMode.DISABLED) {
        MseHandshake.Channel channel;
        try {
          channel = MseHandshake.respond(in, out, first, servedHashes.get(), mode, null);
        } catch (IOException e) {
          logger.debug("Closing %s: encryption handshake failed: %s", remote, e.getMessage());
          return;
        }
        in = channel.in();
        out = channel.out();
        encrypted = channel.encrypted();
        byte[] firstDecrypted = readUpTo(in, 20);
        if (firstDecrypted == null) {
          return;
        }
        handshake = readHandshake(in, firstDecrypted);
      } else {
        logger.debug("Closing %s: not a BitTorrent handshake", remote);
        return;
      }
      if (handshake == null || !startsLikeBitTorrent(handshake)) {
        logger.debug("Closing %s: not a BitTorrent handshake", remote);
        return;
      }
      byte[] infoHash = Arrays.copyOfRange(handshake, 28, 48);
      TorrentSession session = sessions.apply(infoHash);
      if (session == null || !session.isAcceptingPeers()) {
        logger.debug("Closing %s: no running torrent for the info hash it asked for", remote);
        return;
      }
      String torrentId = HexFormat.of().formatHex(infoHash);
      if (!limits.beginConnect(torrentId)) {
        logger.debug("Connection limit reached, refusing %s", remote);
        return;
      }
      // Claim the socket against expiration or listener shutdown before transferring the reservation.
      Long deadline = releasePending(socket);
      handedOver = deadline != null && System.nanoTime() - deadline < 0;
      if (!handedOver) {
        limits.endConnect(torrentId);
        return;
      }
      session.acceptInboundPeer(socket, remote, handshake, in, out, encrypted);
    } catch (IOException e) {
      logger.debug("Inbound connection from %s failed: %s", remote, e.getMessage());
    } finally {
      if (!handedOver) {
        closeSocket(socket);
        releasePending(socket);
      }
    }
  }

  /** Read exactly {@code length} bytes, or return null if the connection ends first. */
  private static byte[] readUpTo(InputStream in, int length) throws IOException {
    byte[] data = new byte[length];
    int read = 0;
    while (read < length) {
      int n = in.read(data, read, length - read);
      if (n < 0) {
        return null;
      }
      read += n;
    }
    return data;
  }

  /** Complete a handshake whose first 20 bytes are known. */
  private static byte[] readHandshake(InputStream in, byte[] first) throws IOException {
    byte[] rest = readUpTo(in, HANDSHAKE_SIZE - first.length);
    if (rest == null) {
      return null;
    }
    byte[] handshake = Arrays.copyOf(first, HANDSHAKE_SIZE);
    System.arraycopy(rest, 0, handshake, first.length, rest.length);
    return handshake;
  }

  private static boolean startsLikeBitTorrent(byte[] handshake) {
    return (handshake[0] & 0xFF) == PROTOCOL.length()
        && new String(handshake, 1, PROTOCOL.length(), StandardCharsets.US_ASCII).equals(PROTOCOL);
  }

  private static void closeSocket(Socket socket) {
    try {
      socket.close();
    } catch (IOException ignored) {
      // Closing anyway.
    }
  }

  @Override
  public void close() {
    List<Socket> unfinished;
    synchronized (pending) {
      if (!open) {
        return;
      }
      open = false;
      unfinished = List.copyOf(pending.keySet());
      pending.clear();
      handlers.shutdown();
    }
    try {
      server.close();
    } catch (IOException ignored) {
      // Closing anyway.
    }
    unfinished.forEach(InboundListener::closeSocket);
  }
}
