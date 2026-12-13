package com.example.jtorrent.utp;

import com.example.jtorrent.core.PeriodicRunner;
import com.example.jtorrent.logging.Logger;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;

/**
 * All uTP connections on one UDP socket: hands each datagram to its connection, answers SYNs, refuses strays with a
 * RESET and drives the timers. The socket is shared with the DHT; {@link UtpPacket#looksLikeUtp} tells them apart.
 */
public final class UtpMultiplexer implements AutoCloseable {

  /** Sends one datagram. */
  @FunctionalInterface
  public interface Sender {
    /**
     * Send a datagram.
     *
     * @param data the bytes
     * @param to where to
     * @throws IOException if it cannot be sent
     */
    void send(byte[] data, InetSocketAddress to) throws IOException;
  }

  /** How often the timers run. */
  public static final long TICK_MILLIS = 50;
  /** Most connections at once; more SYNs are refused. */
  public static final int MAX_CONNECTIONS = 512;

  private static final Logger LOGGER = Logger.getLogger(UtpMultiplexer.class);

  final ReentrantLock lock = new ReentrantLock();
  private final Sender sender;
  private final LongSupplier micros;
  private final RandomGenerator random;
  private final Map<Key, UtpConnection> connections = new HashMap<>();
  private final Runnable cancelTicks;
  private volatile Consumer<UtpSocket> acceptor;
  private volatile boolean closed;

  private record Key(InetSocketAddress remote, int recvId) {
  }

  /**
   * A multiplexer on a real clock.
   *
   * @param sender sends datagrams from the shared socket
   * @return the multiplexer
   */
  public static UtpMultiplexer onSystemClock(Sender sender) {
    return new UtpMultiplexer(sender, () -> System.nanoTime() / 1000, PeriodicRunner.system(),
        new java.security.SecureRandom());
  }

  /**
   * A multiplexer.
   *
   * @param sender sends datagrams from the shared socket
   * @param micros the clock, in microseconds
   * @param runner runs the timers
   * @param random picks connection ids and first sequence numbers
   */
  public UtpMultiplexer(Sender sender, LongSupplier micros, PeriodicRunner runner, RandomGenerator random) {
    this.sender = sender;
    this.micros = micros;
    this.random = random;
    this.cancelTicks = runner.schedule(TICK_MILLIS, this::tick);
  }

  /**
   * Accept incoming connections with this handler (it must return quickly); without one, SYNs are refused.
   *
   * @param acceptor gets each new connection
   */
  public void onAccept(Consumer<UtpSocket> acceptor) {
    this.acceptor = acceptor;
  }

  /**
   * A new unconnected socket; {@link UtpSocket#connect} dials.
   *
   * @return the socket
   */
  public UtpSocket newSocket() {
    return new UtpSocket(this, null);
  }

  /**
   * Hand a received datagram to uTP.
   *
   * @param data the datagram
   * @param length its length
   * @param from the sender
   * @return true if it was uTP (whether or not it was valid), false if it belongs to someone else (the DHT)
   */
  public boolean offer(byte[] data, int length, InetSocketAddress from) {
    if (!UtpPacket.looksLikeUtp(data, length)) {
      return false;
    }
    Optional<UtpPacket> parsed = UtpPacket.parse(data, length);
    if (parsed.isEmpty() || closed) {
      return true;
    }
    UtpPacket packet = parsed.get();
    UtpSocket accepted = null;
    lock.lock();
    try {
      long now = micros.getAsLong();
      if (packet.type() == UtpPacket.ST_SYN) {
        accepted = handleSyn(packet, from, now);
      } else if (packet.type() == UtpPacket.ST_RESET) {
        for (UtpConnection c : connections.values()) {
          if (c.remote.equals(from) && (c.recvId == packet.connectionId() || c.sendId == packet.connectionId())) {
            c.receive(packet, now);
          }
        }
        sweep();
      } else {
        UtpConnection c = connections.get(new Key(from, packet.connectionId()));
        if (c == null) {
          reset(from, packet.connectionId(), packet.seqNr(), now);
        } else {
          c.receive(packet, now);
          if (c.finished()) {
            connections.remove(new Key(from, c.recvId));
          }
        }
      }
    } finally {
      lock.unlock();
    }
    if (accepted != null) {
      Consumer<UtpSocket> handler = acceptor;
      if (handler != null) {
        handler.accept(accepted);
      }
    }
    return true;
  }

  private UtpSocket handleSyn(UtpPacket syn, InetSocketAddress from, long now) {
    Key key = new Key(from, (syn.connectionId() + 1) & 0xffff);
    UtpConnection existing = connections.get(key);
    if (existing != null) {
      existing.receive(syn, now);
      return null;
    }
    if (acceptor == null || connections.size() >= MAX_CONNECTIONS) {
      reset(from, syn.connectionId(), syn.seqNr(), now);
      return null;
    }
    UtpConnection c = new UtpConnection(this, from, key.recvId(), syn.connectionId(),
        UtpConnection.State.CONNECTED, now);
    c.seqNr = random.nextInt(0x10000);
    c.ackNr = syn.seqNr();
    c.peerWindow = syn.windowSize();
    c.replyMicros = (now - syn.timestampMicros()) & 0xffffffffL;
    connections.put(key, c);
    c.sendAck(now);
    return new UtpSocket(this, c);
  }

  private void reset(InetSocketAddress to, int connectionId, int ackNr, long now) {
    transmit(new UtpPacket(UtpPacket.ST_RESET, connectionId, now & 0xffffffffL, 0, 0, random.nextInt(0x10000),
        ackNr, null, null), to);
  }

  /** Open a connection (called by {@link UtpSocket#connect}). */
  UtpConnection open(InetSocketAddress remote) throws IOException {
    lock.lock();
    try {
      if (closed) {
        throw new IOException("uTP is shut down");
      }
      if (connections.size() >= MAX_CONNECTIONS) {
        throw new IOException("Too many uTP connections");
      }
      int recvId;
      do {
        recvId = random.nextInt(0x10000);
      } while (connections.containsKey(new Key(remote, recvId)));
      long now = micros.getAsLong();
      UtpConnection c = new UtpConnection(this, remote, recvId, recvId + 1, UtpConnection.State.SYN_SENT, now);
      c.seqNr = random.nextInt(0x10000);
      connections.put(new Key(remote, c.recvId), c);
      c.startConnect(now);
      return c;
    } finally {
      lock.unlock();
    }
  }

  void transmit(UtpPacket packet, InetSocketAddress to) {
    try {
      sender.send(packet.encode(), to);
    } catch (IOException e) {
      LOGGER.debug("uTP send to %s failed: %s", to, e.getMessage());
    }
  }

  long now() {
    return micros.getAsLong();
  }

  /** Run the timers of every connection (retransmission, keep-alive, idle timeout) and forget finished ones. */
  public void tick() {
    lock.lock();
    try {
      long now = micros.getAsLong();
      for (UtpConnection c : new ArrayList<>(connections.values())) {
        c.tick(now);
      }
      sweep();
    } finally {
      lock.unlock();
    }
  }

  private void sweep() {
    connections.values().removeIf(UtpConnection::finished);
  }

  /**
   * Connections open now.
   *
   * @return the count
   */
  public int connectionCount() {
    lock.lock();
    try {
      return connections.size();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void close() {
    closed = true;
    cancelTicks.run();
    lock.lock();
    try {
      List<UtpConnection> all = new ArrayList<>(connections.values());
      for (UtpConnection c : all) {
        if (c.state == UtpConnection.State.CONNECTED) {
          c.send(UtpPacket.ST_RESET, c.seqNr, null, micros.getAsLong());
        }
        c.fail(new java.net.SocketException("uTP is shut down"));
      }
      connections.clear();
    } finally {
      lock.unlock();
    }
  }
}
