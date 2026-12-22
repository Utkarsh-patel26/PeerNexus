package com.example.jtorrent.share;

import com.example.jtorrent.holepunch.PunchService;
import com.example.jtorrent.holepunch.RelayTags;
import com.example.jtorrent.net.RelaySocket;
import com.example.jtorrent.relay.RelayClient;
import com.example.jtorrent.relay.RelayEndpoint;
import com.example.jtorrent.relay.RelaySession;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The ways a recipient can reach the sender named in a link, other than the addresses in the link itself: a session
 * through a relay (which carries the transfer from the first second) and a direct connection punched through both
 * routers (which replaces the relay once it opens).
 */
public final class SenderPaths {

  /** A way to open a transfer session to the sender; the default goes through {@link SenderLocator}. */
  @FunctionalInterface
  public interface Dialer {
    /**
     * Open a session.
     *
     * @param tag the 32 bytes the sender sees with the request
     * @return the open session
     * @throws IOException if no relay connects the two
     */
    SenderLocator.Found open(byte[] tag) throws IOException;

    /** Open a second logical session on the transfer connection, retaining its existing relay registration. */
    default RelaySession coordinate(RelayClient client, byte[] sender, byte[] tag, Duration timeout) throws IOException {
      return client.open(sender, tag, timeout);
    }
  }

  private final byte[] senderNodeId;
  private final Dialer dialer;
  private final AtomicReference<RelayClient> transfer = new AtomicReference<>();
  private final Supplier<PunchService> punch;
  private final Duration punchTime;
  private final RetryBackoff backoff;
  private final SecureRandom random = new SecureRandom();
  private final Map<InetSocketAddress, Socket> punched = new ConcurrentHashMap<>();
  private final java.util.Set<InetSocketAddress> senderAddresses = ConcurrentHashMap.newKeySet();

  /**
   * Create the paths to one sender.
   *
   * @param senderNodeId the sender's NodeId
   * @param dialer opens relay sessions to it
   * @param punch the service that opens direct connections, or null when none can be opened from here
   * @param punchTime how long one punch may take
   * @param backoff how long to wait before punching again after a failure
   */
  public SenderPaths(byte[] senderNodeId, Dialer dialer, Supplier<PunchService> punch, Duration punchTime,
      RetryBackoff backoff) {
    this.senderNodeId = senderNodeId.clone();
    this.dialer = dialer;
    this.punch = punch;
    this.punchTime = punchTime;
    this.backoff = backoff;
  }

  /**
   * Paths that go through the relays of a link and the sender's DHT record.
   *
   * @param senderNodeId the sender's NodeId
   * @param relays the relays named in the link
   * @param locator finds the sender
   * @param punch the service that opens direct connections, or null
   * @return the paths
   */
  public static SenderPaths through(byte[] senderNodeId, List<RelayEndpoint> relays, SenderLocator locator,
      Supplier<PunchService> punch) {
    return new SenderPaths(senderNodeId, tag -> locator.open(senderNodeId, relays, tag), punch,
        PunchService.PUNCH_TIME, RetryBackoff.forPunching());
  }

  /**
   * The made-up address under which the relayed path is dialled.
   *
   * @return the address
   */
  public InetSocketAddress relayAddress() {
    return RelaySocket.addressOf(senderNodeId);
  }

  /**
   * How a relay session to the sender is opened for a transfer.
   *
   * @return the opener for a {@link com.example.jtorrent.net.RelayTransport}
   */
  public RelaySocket.Opener opener() {
    return (remote, timeoutMillis) -> {
      SenderLocator.Found found = dialer.open(RelayTags.transfer(random));
      RelayClient client = found.client();
      transfer.set(client);
      return new RelaySocket.Opened(found.session(), senderNodeId, () -> {
        transfer.compareAndSet(client, null);
        client.close();
      });
    };
  }

  /**
   * Whether a direct connection can be tried from here at all.
   *
   * @return true when a punch service is available
   */
  public boolean canPunch() {
    return punch != null && punch.get() != null;
  }

  /**
   * How long to wait before punching again after a failure.
   *
   * @return the schedule of waits
   */
  public RetryBackoff backoff() {
    return backoff;
  }

  /**
   * Try to open a direct connection to the sender: a second relay session carries the coordination, and the relay is
   * not needed for the connection that results.
   *
   * @return the connected socket and the address it reaches, or empty if no direct path opened
   * @throws InterruptedException if interrupted
   */
  public Optional<InetSocketAddress> punchDirect() throws InterruptedException {
    PunchService service = punch == null ? null : punch.get();
    if (service == null) {
      return Optional.empty();
    }
    // Registering this node again at that relay disconnects the transfer we are trying to upgrade.
    RelayClient client = transfer.get();
    if (client == null) {
      return Optional.empty();
    }
    RelaySession coordination;
    try {
      coordination = dialer.coordinate(client, senderNodeId, RelayTags.punch(random), punchTime);
    } catch (IOException e) {
      return Optional.empty();
    }
    try {
      Optional<Socket> socket = service.initiate(PunchService.channel(coordination), punchTime);
      if (socket.isEmpty() || !(socket.get().getRemoteSocketAddress() instanceof InetSocketAddress remote)) {
        socket.ifPresent(SenderPaths::closeQuietly);
        return Optional.empty();
      }
      senderAddresses.add(remote);
      Socket previous = punched.put(remote, socket.get());
      if (previous != null) {
        closeQuietly(previous);
      }
      return Optional.of(remote);
    } catch (IOException e) {
      return Optional.empty();
    } finally {
      coordination.close();
    }
  }

  /**
   * Take the punched connection to an address, once.
   *
   * @param address the address a punch returned
   * @return the connected socket, or null if none waits there
   */
  public Socket takePunched(InetSocketAddress address) {
    return punched.remove(address);
  }

  /**
   * Whether an address is one this sender was reached at by a punch or through a relay (proven to be the sender by the
   * Noise handshake that follows).
   *
   * @param address any address
   * @return true for the relay's made-up address and for every address a punch returned
   */
  public boolean isSenderAddress(InetSocketAddress address) {
    return address.equals(relayAddress()) || senderAddresses.contains(address);
  }

  /** Close connections that were punched and never used. */
  public void close() {
    punched.values().forEach(SenderPaths::closeQuietly);
    punched.clear();
  }

  private static void closeQuietly(Socket socket) {
    try {
      socket.close();
    } catch (IOException ignored) {
      // closing anyway
    }
  }
}
