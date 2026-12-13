package com.example.jtorrent.holepunch;

import com.example.jtorrent.net.TcpDialer;
import com.example.jtorrent.relay.RelaySession;
import com.example.jtorrent.utp.UdpPort;
import com.example.jtorrent.utp.UtpSocket;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * Opens a direct connection between this node and another through their NATs, coordinated over a relay session.
 * Both a UDP punch (uTP) and a TCP simultaneous open start at the moment the coordination says, and the first
 * connection that comes up wins; the other attempt is closed. The caller runs the Noise handshake on the result,
 * which proves the other end is the node it expected.
 */
public final class PunchService implements AutoCloseable {

  /** How long the UDP probes and the TCP attempts keep going. */
  public static final Duration PUNCH_TIME = Duration.ofSeconds(10);
  /** How long the dialling side waits for the uTP handshake after a hole is open. */
  static final int DIAL_MILLIS = 5_000;

  private final Supplier<UdpPort> udp;
  private final IntSupplier tcpPort;
  private final Supplier<List<Candidate>> local;
  private final LongSupplier nanos;
  private final RandomGenerator random;
  private final Duration punchTime;
  private final TcpDialer dialer;
  private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
    Thread t = new Thread(r, "punch-timer");
    t.setDaemon(true);
    return t;
  });
  private final ExecutorService workers = Executors.newCachedThreadPool(r -> {
    Thread t = new Thread(r, "punch-worker");
    t.setDaemon(true);
    return t;
  });
  private final Map<String, CompletableFuture<Socket>> expectedInbound = new ConcurrentHashMap<>();

  /**
   * Create the service.
   *
   * @param udp the shared UDP port, or null when uTP is off (then only TCP is tried)
   * @param tcpPort the listening port TCP simultaneous opens leave from, or 0 to leave TCP out
   * @param local this node's addresses
   * @param nanos a monotonic clock
   * @param random picks nonces
   * @param punchTime how long the probes and attempts run
   */
  public PunchService(Supplier<UdpPort> udp, IntSupplier tcpPort, Supplier<List<Candidate>> local, LongSupplier nanos,
      RandomGenerator random, Duration punchTime) {
    this(udp, tcpPort, local, nanos, random, punchTime, TcpDialer.system());
  }

  /**
   * Create the service with another way to open TCP connections (an emulated network in tests).
   *
   * @param udp the shared UDP port, or null when uTP is off (then only TCP is tried)
   * @param tcpPort the listening port TCP simultaneous opens leave from, or 0 to leave TCP out
   * @param local this node's addresses
   * @param nanos a monotonic clock
   * @param random picks nonces
   * @param punchTime how long the probes and attempts run
   * @param dialer opens the TCP attempts
   */
  public PunchService(Supplier<UdpPort> udp, IntSupplier tcpPort, Supplier<List<Candidate>> local, LongSupplier nanos,
      RandomGenerator random, Duration punchTime, TcpDialer dialer) {
    this.dialer = dialer;
    this.udp = udp;
    this.tcpPort = tcpPort;
    this.local = local;
    this.nanos = nanos;
    this.random = random;
    this.punchTime = punchTime;
  }

  /**
   * This node's addresses, as sent to the other node.
   *
   * @return the candidates
   */
  public List<Candidate> localCandidates() {
    return local.get();
  }

  /** The two ends of a relay session as a coordination channel. */
  public static PunchCoordinator.Channel channel(RelaySession session) {
    return new PunchCoordinator.Channel() {
      @Override
      public void send(byte[] data) throws IOException {
        session.send(data);
      }

      @Override
      public byte[] receive(Duration timeout) throws IOException {
        return session.receive(timeout);
      }
    };
  }

  /**
   * Run the exchange as the node that wants the direct connection.
   *
   * @param channel the relay session to the other node
   * @param timeout how long to wait for the other node at each step
   * @return the connected socket (uTP or TCP), or empty if no path opened
   * @throws IOException if the exchange over the relay fails
   * @throws InterruptedException if interrupted
   */
  public Optional<Socket> initiate(PunchCoordinator.Channel channel, Duration timeout)
      throws IOException, InterruptedException {
    CompletableFuture<PunchCoordinator.Go> go = new CompletableFuture<>();
    new PunchCoordinator(channel, nanos, (millis, task) -> timer.schedule(task, millis, TimeUnit.MILLISECONDS),
        local, random).initiate(timeout, go::complete);
    return race(waitFor(go, timeout));
  }

  /**
   * Run the exchange as the node that was asked.
   *
   * @param channel the relay session to the other node
   * @param timeout how long to wait for the other node at each step
   * @return the connected socket (uTP or TCP), or empty if no path opened
   * @throws IOException if the exchange over the relay fails
   * @throws InterruptedException if interrupted
   */
  public Optional<Socket> respond(PunchCoordinator.Channel channel, Duration timeout)
      throws IOException, InterruptedException {
    CompletableFuture<PunchCoordinator.Go> go = new CompletableFuture<>();
    new PunchCoordinator(channel, nanos, (millis, task) -> timer.schedule(task, millis, TimeUnit.MILLISECONDS),
        local, random).respond(timeout, go::complete);
    return race(waitFor(go, timeout));
  }

  private static PunchCoordinator.Go waitFor(CompletableFuture<PunchCoordinator.Go> go, Duration timeout)
      throws IOException, InterruptedException {
    try {
      return go.get(timeout.toMillis() + 5_000, TimeUnit.MILLISECONDS);
    } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
      throw new IOException("The punch never started", e);
    }
  }

  /**
   * Offer an incoming uTP connection to a punch that is waiting for one from that address.
   *
   * @param socket the accepted connection
   * @return true if a punch took it, false if it is an ordinary incoming connection
   */
  public boolean offerInbound(Socket socket) {
    if (!(socket.getRemoteSocketAddress() instanceof InetSocketAddress remote)) {
      return false;
    }
    CompletableFuture<Socket> waiting = expectedInbound.remove(key(remote.getAddress()));
    return waiting != null && waiting.complete(socket);
  }

  private static String key(InetAddress address) {
    return address.getHostAddress();
  }

  /** Start the UDP and TCP attempts and return the first connection that comes up. */
  private Optional<Socket> race(PunchCoordinator.Go go) throws InterruptedException {
    java.util.concurrent.ExecutorCompletionService<Optional<Socket>> done =
        new java.util.concurrent.ExecutorCompletionService<>(workers);
    int started = 0;
    UdpPort port = udp.get();
    if (port != null) {
      done.submit(() -> udpPath(port, go));
      started++;
    }
    int tcp = tcpPort.getAsInt();
    if (tcp > 0) {
      done.submit(() -> TcpPuncher.simultaneousOpen(dialer, tcp, go.remote(), punchTime));
      started++;
    }
    if (started == 0) {
      return Optional.empty();
    }
    Optional<Socket> winner = Optional.empty();
    for (int i = 0; i < started; i++) {
      try {
        Optional<Socket> result = done.take().get();
        if (result.isPresent()) {
          if (winner.isPresent()) {
            closeQuietly(result.get()); // the slower path: not needed
          } else {
            winner = result;
          }
        }
      } catch (java.util.concurrent.ExecutionException e) {
        // that path failed; the other may still work
        continue;
      }
      if (winner.isPresent()) {
        break;
      }
    }
    for (CompletableFuture<Socket> waiting : expectedInbound.values()) {
      waiting.cancel(true);
    }
    expectedInbound.clear();
    return winner;
  }

  private Optional<Socket> udpPath(UdpPort port, PunchCoordinator.Go go) throws IOException, InterruptedException {
    CompletableFuture<Socket> inbound = new CompletableFuture<>();
    if (!go.initiator()) {
      for (Candidate c : go.remote()) {
        expectedInbound.put(key(c.address().getAddress()), inbound);
      }
    }
    Optional<InetSocketAddress> heard = new UdpPuncher(port).punch(go.remote(), go.nonce(), punchTime);
    if (heard.isEmpty()) {
      return Optional.empty();
    }
    if (go.initiator()) {
      UtpSocket socket = port.utp().newSocket();
      try {
        socket.connect(heard.get(), DIAL_MILLIS);
        return Optional.of(socket);
      } catch (IOException e) {
        socket.close();
        return Optional.empty();
      }
    }
    expectedInbound.put(key(heard.get().getAddress()), inbound);
    try {
      return Optional.of(inbound.get(punchTime.toMillis(), TimeUnit.MILLISECONDS));
    } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException
        | java.util.concurrent.CancellationException e) {
      return Optional.empty();
    }
  }

  private static void closeQuietly(Socket socket) {
    try {
      socket.close();
    } catch (IOException ignored) {
      // closing anyway
    }
  }

  @Override
  public void close() {
    timer.shutdownNow();
    workers.shutdownNow();
  }
}
