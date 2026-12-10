package com.example.jtorrent.core;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.scheduler.PeerConnectionManager;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Predicate;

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

  private final ServerSocket server;
  private final Predicate<InetAddress> banned;
  private final Function<byte[], TorrentSession> sessions;
  private final PeerConnectionManager limits;
  private final ExecutorService handlers = Executors.newCachedThreadPool(r -> {
    Thread thread = new Thread(r, "Inbound-Peer");
    thread.setDaemon(true);
    return thread;
  });
  private final AtomicBoolean open = new AtomicBoolean(true);
  private final Thread acceptor;

  /**
   * Start listening.
   *
   * @param port TCP port to listen on
   * @param banned says whether an address is banned (checked before anything is read)
   * @param sessions finds the running session of an info hash, or null
   * @param limits connection limits shared by all torrents
   * @throws IOException if the port cannot be bound
   */
  public InboundListener(int port, Predicate<InetAddress> banned, Function<byte[], TorrentSession> sessions,
      PeerConnectionManager limits) throws IOException {
    this.banned = banned;
    this.sessions = sessions;
    this.limits = limits;
    this.server = new ServerSocket(port);
    this.server.setSoTimeout(1000);
    this.acceptor = new Thread(this::acceptLoop, "Inbound-Peer-Listener");
    this.acceptor.setDaemon(true);
    this.acceptor.start();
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

  private void acceptLoop() {
    while (open.get()) {
      try {
        Socket socket = server.accept();
        handlers.submit(() -> serve(socket));
      } catch (SocketTimeoutException e) {
        // look at the open flag again
      } catch (IOException e) {
        if (open.get()) {
          logger.warn("Error accepting a connection: %s", e.getMessage());
        }
      }
    }
  }

  private void serve(Socket socket) {
    InetSocketAddress remote = (InetSocketAddress) socket.getRemoteSocketAddress();
    boolean handedOver = false;
    String torrentId = null;
    boolean reserved = false;
    try {
      if (remote != null && banned.test(remote.getAddress())) {
        logger.info("Refusing incoming connection from banned address %s", remote);
        return;
      }
      socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
      byte[] handshake = readHandshake(socket.getInputStream());
      if (handshake == null) {
        logger.debug("Closing %s: not a BitTorrent handshake", remote);
        return;
      }
      byte[] infoHash = Arrays.copyOfRange(handshake, 28, 48);
      TorrentSession session = sessions.apply(infoHash);
      if (session == null || !session.isAcceptingPeers()) {
        logger.debug("Closing %s: no running torrent for the info hash it asked for", remote);
        return;
      }
      torrentId = hex(infoHash);
      if (!limits.beginConnect(torrentId)) {
        logger.debug("Connection limit reached, refusing %s", remote);
        return;
      }
      reserved = true;
      handedOver = true;
      reserved = false; // the session releases the reservation
      session.acceptInboundPeer(socket, remote, handshake);
    } catch (IOException e) {
      logger.debug("Inbound connection from %s failed: %s", remote, e.getMessage());
    } finally {
      if (reserved) {
        limits.endConnect(torrentId);
      }
      if (!handedOver) {
        try {
          socket.close();
        } catch (IOException ignored) {
          // already closed
        }
      }
    }
  }

  private static byte[] readHandshake(InputStream in) throws IOException {
    byte[] handshake = new byte[HANDSHAKE_SIZE];
    int read = 0;
    while (read < HANDSHAKE_SIZE) {
      int n = in.read(handshake, read, HANDSHAKE_SIZE - read);
      if (n < 0) {
        return null;
      }
      read += n;
      if (read >= 20 && !startsLikeBitTorrent(handshake)) {
        return null;
      }
    }
    return handshake;
  }

  private static boolean startsLikeBitTorrent(byte[] handshake) {
    return (handshake[0] & 0xFF) == PROTOCOL.length()
        && new String(handshake, 1, PROTOCOL.length(), StandardCharsets.US_ASCII).equals(PROTOCOL);
  }

  private static String hex(byte[] bytes) {
    StringBuilder sb = new StringBuilder();
    for (byte b : bytes) {
      sb.append(String.format("%02x", b));
    }
    return sb.toString();
  }

  @Override
  public void close() {
    if (open.compareAndSet(true, false)) {
      try {
        server.close();
      } catch (IOException ignored) {
        // closing
      }
      handlers.shutdownNow();
    }
  }
}
