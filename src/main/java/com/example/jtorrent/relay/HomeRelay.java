package com.example.jtorrent.relay;

import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.logging.Logger;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps this node registered with the best of its configured relays: the lowest-latency one that works, re-checked
 * now and then, with the others as backups. It reconnects with jittered exponential backoff, moves at once when a
 * relay says it is shutting down, and registers again after a network change.
 */
public final class HomeRelay implements AutoCloseable {

  private static final Logger logger = Logger.getLogger(HomeRelay.class);
  /** A different relay has to be this much quicker, and at least {@link #MIN_GAIN_NANOS} quicker, to be worth a move. */
  private static final double SWITCH_RATIO = 0.7;
  private static final long MIN_GAIN_NANOS = 15_000_000L;
  private static final long FLAP_MILLIS = 2_000;
  private static final int PROBE_TIMEOUT_MILLIS = 3_000;

  /** Measures how long a relay takes to answer, in nanoseconds; {@link Long#MAX_VALUE} when unreachable. */
  public interface Prober {
    long probeNanos(RelayEndpoint endpoint);
  }

  /** Told when the node gains or loses its home relay. */
  public interface Listener {
    void connected(RelayEndpoint endpoint, RelayClient client);

    void disconnected(RelayEndpoint endpoint);
  }

  /** Tunables; the defaults suit real use and tests shorten them. */
  public static final class Options {
    Prober prober;
    Backoff backoff;
    long recheckMillis = 600_000;
    long avoidMillis = 30_000;
    javax.net.ssl.SSLContext tls;
    Listener listener;

    public Options prober(Prober value) {
      this.prober = value;
      return this;
    }

    public Options backoff(Backoff value) {
      this.backoff = value;
      return this;
    }

    public Options recheckMillis(long value) {
      this.recheckMillis = value;
      return this;
    }

    public Options avoidMillis(long value) {
      this.avoidMillis = value;
      return this;
    }

    public Options tls(javax.net.ssl.SSLContext value) {
      this.tls = value;
      return this;
    }

    public Options listener(Listener value) {
      this.listener = value;
      return this;
    }
  }

  private final List<RelayEndpoint> endpoints;
  private final NodeIdentity identity;
  private final RelayClient.Incoming incoming;
  private final Options options;
  private final Prober prober;
  private final Backoff backoff;
  private final Map<RelayEndpoint, Long> avoidUntil = new ConcurrentHashMap<>();
  private final LinkedBlockingQueue<String> wake = new LinkedBlockingQueue<>();
  private final ReentrantLock switching = new ReentrantLock();
  private volatile RelayClient current;
  private volatile RelayEndpoint currentEndpoint;
  private volatile boolean closed;
  private volatile boolean skipBackoff;
  private Thread thread;

  /**
   * Create the manager; nothing connects until {@link #start()}.
   *
   * @param endpoints the configured relays, in no particular order
   * @param identity this node's keys
   * @param incoming what to do with connect requests that arrive through the relay
   * @param options tunables
   */
  public HomeRelay(List<RelayEndpoint> endpoints, NodeIdentity identity, RelayClient.Incoming incoming,
      Options options) {
    this.endpoints = List.copyOf(endpoints);
    this.identity = identity;
    this.incoming = incoming;
    this.options = options;
    this.prober = options.prober != null ? options.prober : HomeRelay::tcpConnectTime;
    this.backoff = options.backoff != null ? options.backoff
        : new Backoff(1000, 60_000, new java.security.SecureRandom());
  }

  /** Start connecting in the background. */
  public void start() {
    thread = Thread.ofPlatform().daemon().name("home-relay").start(this::run);
  }

  public Optional<RelayClient> client() {
    return Optional.ofNullable(current);
  }

  public Optional<RelayEndpoint> endpoint() {
    return Optional.ofNullable(currentEndpoint);
  }

  /** The network changed under us: drop the connection and register again so the relay sees the new address. */
  public void networkChanged() {
    skipBackoff = true;
    RelayClient client = current;
    if (client != null) {
      client.close();
    } else {
      wake.offer("network");
    }
  }

  /** Probe every relay again now and move to a clearly faster one. */
  public void recheck() {
    switching.lock();
    try {
      if (!closed && current != null) {
        maybeSwitch();
      }
    } finally {
      switching.unlock();
    }
  }

  @Override
  public void close() {
    closed = true;
    wake.offer("close");
    RelayClient client = current;
    current = null;
    currentEndpoint = null;
    if (client != null) {
      client.close();
    }
    if (thread != null) {
      thread.interrupt();
    }
  }

  private void run() {
    long connectedAt = 0;
    while (!closed) {
      try {
        if (current == null) {
          long wait = 0;
          switching.lock();
          try {
            connectBest();
            connectedAt = System.currentTimeMillis();
          } catch (IOException e) {
            wait = backoff.nextDelayMillis();
            logger.info("No relay reachable ({}); trying again in {} ms", e.getMessage(), wait);
          } finally {
            switching.unlock();
          }
          if (wait > 0) {
            wake.poll(wait, TimeUnit.MILLISECONDS);
          }
          continue;
        }
        String event = wake.poll(options.recheckMillis, TimeUnit.MILLISECONDS);
        if (event == null) {
          recheck();
        } else if (current == null && !closed) {
          boolean flapped = System.currentTimeMillis() - connectedAt < FLAP_MILLIS && !skipBackoff;
          skipBackoff = false;
          if (flapped) {
            wake.poll(backoff.nextDelayMillis(), TimeUnit.MILLISECONDS);
          } else {
            backoff.reset();
          }
        }
      } catch (InterruptedException e) {
        return;
      }
    }
  }

  /** Probe, rank and connect to the first relay that accepts us. */
  private void connectBest() throws IOException {
    IOException last = new IOException("No relay is configured");
    for (RelayEndpoint endpoint : rank().keySet()) {
      try {
        adopt(endpoint, RelayClient.connect(endpoint, identity, incoming, options.tls));
        return;
      } catch (IOException e) {
        avoid(endpoint);
        last = e;
      }
    }
    throw last;
  }

  /** The reachable relays, quickest first, those we were told to avoid last, mapped to their latency. */
  private Map<RelayEndpoint, Long> rank() {
    long now = System.currentTimeMillis();
    Map<RelayEndpoint, Long> measured = new ConcurrentHashMap<>();
    List<Thread> probes = new ArrayList<>();
    for (RelayEndpoint endpoint : endpoints) {
      probes.add(Thread.ofVirtual().start(() -> measured.put(endpoint, prober.probeNanos(endpoint))));
    }
    for (Thread probe : probes) {
      try {
        probe.join();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
    }
    List<RelayEndpoint> order = new ArrayList<>(measured.keySet());
    order.removeIf(endpoint -> measured.get(endpoint) == Long.MAX_VALUE);
    order.sort(Comparator.<RelayEndpoint>comparingInt(e -> avoidUntil.getOrDefault(e, 0L) > now ? 1 : 0)
        .thenComparingLong(measured::get));
    Map<RelayEndpoint, Long> ranked = new java.util.LinkedHashMap<>();
    for (RelayEndpoint endpoint : order) {
      ranked.put(endpoint, measured.get(endpoint));
    }
    return ranked;
  }

  private void maybeSwitch() {
    Map<RelayEndpoint, Long> ranked = rank();
    RelayEndpoint here = currentEndpoint;
    if (here == null || ranked.isEmpty()) {
      return;
    }
    RelayEndpoint best = ranked.keySet().iterator().next();
    long bestNanos = ranked.get(best);
    long hereNanos = ranked.getOrDefault(here, Long.MAX_VALUE);
    boolean worthIt = hereNanos == Long.MAX_VALUE
        || bestNanos < hereNanos * SWITCH_RATIO && hereNanos - bestNanos >= MIN_GAIN_NANOS;
    if (best.equals(here) || !worthIt || avoidUntil.getOrDefault(best, 0L) > System.currentTimeMillis()) {
      return;
    }
    try {
      RelayClient replacement = RelayClient.connect(best, identity, incoming, options.tls);
      RelayClient old = current;
      RelayEndpoint oldEndpoint = currentEndpoint;
      adopt(best, replacement);
      if (old != null) {
        old.close();
        notifyDisconnected(oldEndpoint);
      }
    } catch (IOException e) {
      avoid(best);
      logger.info("A faster relay could not be joined: {}", e.getMessage());
    }
  }

  private void adopt(RelayEndpoint endpoint, RelayClient client) {
    current = client;
    currentEndpoint = endpoint;
    client.onShutdown(() -> avoid(endpoint));
    client.onDisconnect(() -> {
      if (current == client) {
        current = null;
        currentEndpoint = null;
        notifyDisconnected(endpoint);
        wake.offer("down");
      }
    });
    if (options.listener != null) {
      options.listener.connected(endpoint, client);
    }
  }

  private void notifyDisconnected(RelayEndpoint endpoint) {
    if (options.listener != null) {
      options.listener.disconnected(endpoint);
    }
  }

  private void avoid(RelayEndpoint endpoint) {
    avoidUntil.put(endpoint, System.currentTimeMillis() + options.avoidMillis);
  }

  private static long tcpConnectTime(RelayEndpoint endpoint) {
    long start = System.nanoTime();
    try (Socket socket = new Socket()) {
      socket.connect(new InetSocketAddress(endpoint.host(), endpoint.port()), PROBE_TIMEOUT_MILLIS);
      return Math.max(System.nanoTime() - start, 1);
    } catch (IOException e) {
      return Long.MAX_VALUE;
    }
  }
}
