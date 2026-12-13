package com.example.jtorrent.net;

import com.example.jtorrent.relay.RelaySession;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.time.Duration;

/**
 * A relay session as a socket, so the BitTorrent wire protocol, Noise and the incoming-connection listener run over a
 * relayed connection exactly as over TCP. The peer's address is a made-up one inside the unique-local IPv6 range,
 * derived from its NodeId and port 1; nothing can be dialled at it except through the {@link Opener} the socket was
 * made with.
 */
public final class RelaySocket extends Socket {

  /** The port of every relayed peer's made-up address. */
  public static final int PORT = 1;

  /** What a dialled relay socket needs from the node that opens the session. */
  @FunctionalInterface
  public interface Opener {
    /**
     * Open a session to the node behind a made-up address.
     *
     * @param remote the made-up address
     * @param timeoutMillis how long to wait
     * @return the open session
     * @throws IOException if no relay connects the two nodes
     */
    Opened open(InetSocketAddress remote, int timeoutMillis) throws IOException;
  }

  /**
   * An open session.
   *
   * @param session the session
   * @param peerNodeId the other node's id
   * @param onClose runs once when the socket closes (to close the relay connection it came with), or null
   */
  public record Opened(RelaySession session, byte[] peerNodeId, Runnable onClose) {
  }

  private final Opener opener;
  private volatile RelaySession session;
  private volatile Runnable onClose;
  private volatile InetSocketAddress remote;
  private volatile int timeoutMillis;
  private volatile boolean closed;
  private volatile InputStream in;
  private volatile OutputStream out;

  /**
   * Wrap an open session (the node that was asked for a relayed connection).
   *
   * @param session the open session
   * @param peerNodeId the other node's id, which names it
   * @param onClose runs once when the socket closes, or null
   */
  public RelaySocket(RelaySession session, byte[] peerNodeId, Runnable onClose) {
    this.opener = null;
    adopt(session, addressOf(peerNodeId), onClose);
  }

  /**
   * An unconnected socket that opens its session when it is connected (the node that asks for one).
   *
   * @param opener opens the session
   */
  public RelaySocket(Opener opener) {
    this.opener = opener;
  }

  private void adopt(RelaySession opened, InetSocketAddress address, Runnable close) {
    this.session = opened;
    this.onClose = close;
    this.remote = address;
    this.in = opened.inputStream(() -> timeoutMillis > 0 ? Duration.ofMillis(timeoutMillis) : Duration.ofDays(1));
    this.out = opened.outputStream();
  }

  /**
   * The made-up address of a relayed peer.
   *
   * @param nodeId the peer's NodeId
   * @return an address in fd00::/8 with the NodeId's first 15 bytes, port 1
   */
  public static InetSocketAddress addressOf(byte[] nodeId) {
    byte[] bytes = new byte[16];
    bytes[0] = (byte) 0xfd;
    System.arraycopy(nodeId, 0, bytes, 1, Math.min(15, nodeId.length));
    try {
      return new InetSocketAddress(InetAddress.getByAddress(bytes), PORT);
    } catch (java.net.UnknownHostException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Whether an address is the made-up address of a relayed peer.
   *
   * @param address any address
   * @return true for one made by {@link #addressOf}
   */
  public static boolean isRelayAddress(InetSocketAddress address) {
    byte[] bytes = address.getAddress() == null ? new byte[0] : address.getAddress().getAddress();
    return address.getPort() == PORT && bytes.length == 16 && (bytes[0] & 0xff) == 0xfd;
  }

  @Override
  public void connect(SocketAddress endpoint, int timeout) throws IOException {
    if (opener == null || session != null) {
      throw new IOException("A relayed connection is already open");
    }
    if (!(endpoint instanceof InetSocketAddress address) || !isRelayAddress(address)) {
      throw new IOException("Not a relayed peer's address: " + endpoint);
    }
    Opened opened = opener.open(address, timeout);
    adopt(opened.session(), address, opened.onClose());
    if (closed) {
      close();
    }
  }

  @Override
  public void connect(SocketAddress endpoint) throws IOException {
    connect(endpoint, 0);
  }

  @Override
  public InputStream getInputStream() throws IOException {
    if (in == null) {
      throw new IOException("Not connected");
    }
    return in;
  }

  @Override
  public OutputStream getOutputStream() throws IOException {
    if (out == null) {
      throw new IOException("Not connected");
    }
    return out;
  }

  @Override
  public void setSoTimeout(int timeout) {
    this.timeoutMillis = timeout;
  }

  @Override
  public int getSoTimeout() {
    return timeoutMillis;
  }

  @Override
  public boolean isConnected() {
    return session != null;
  }

  @Override
  public boolean isClosed() {
    return closed;
  }

  @Override
  public SocketAddress getRemoteSocketAddress() {
    return remote;
  }

  @Override
  public InetAddress getInetAddress() {
    return remote == null ? null : remote.getAddress();
  }

  @Override
  public int getPort() {
    return remote == null ? 0 : PORT;
  }

  @Override
  public void setTcpNoDelay(boolean on) {
    // nothing to tune over a relay
  }

  @Override
  public void setKeepAlive(boolean on) {
    // the relay keeps its own connection alive
  }

  @Override
  public synchronized void close() {
    if (closed) {
      return;
    }
    closed = true;
    RelaySession current = session;
    if (current != null) {
      current.close();
      Runnable close = onClose;
      if (close != null) {
        close.run();
      }
    }
  }

  @Override
  public String toString() {
    return "RelaySocket[" + remote + "]";
  }
}
