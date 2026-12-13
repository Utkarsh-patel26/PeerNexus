package com.example.jtorrent.discovery;

import com.example.jtorrent.core.PeriodicRunner;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.relay.RateLimiter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Collection;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * BEP 14 Local Service Discovery: announces the torrents this node serves to the local network and reports peers on
 * it that announce the same ones, so transfers between computers on one network need no internet at all.
 */
public final class LocalServiceDiscovery implements AutoCloseable {

  /** How often every served torrent is announced again. */
  public static final long ANNOUNCE_MILLIS = 5 * 60 * 1000L;
  /** BEP 14: a torrent is announced at most once a minute. */
  public static final long MIN_INTERVAL_MILLIS = 60 * 1000L;
  /**
   * An answer to another node's announcement goes out at most this often per torrent, so a node that starts seconds
   * after another still hears of it, and a flood of announcements cannot make this node flood the network.
   */
  public static final long REPLY_INTERVAL_MILLIS = 10 * 1000L;
  /** The most announcements taken from one address within ten seconds. */
  public static final int MAX_PER_SOURCE = 20;

  /** Told about each peer found on the local network. */
  @FunctionalInterface
  public interface Found {
    /**
     * A peer on the local network has this torrent.
     *
     * @param infoHash the torrent
     * @param peer the peer's address (the datagram's source and the announced port)
     */
    void found(byte[] infoHash, InetSocketAddress peer);
  }

  private static final Logger logger = Logger.getLogger(LocalServiceDiscovery.class);
  /** How long an announcement heard for a torrent not served yet is remembered. */
  private static final long HEARD_MILLIS = 15 * 60 * 1000L;
  private static final int MAX_HEARD = 512;
  private static final int MAX_SOURCES = 1024;

  private final List<LsdTransport> transports;
  private final IntSupplier listenPort;
  private final Supplier<Collection<byte[]>> served;
  private final Found found;
  private final LongSupplier millis;
  private final PeriodicRunner runner;
  private final String cookie;
  private final Map<String, Long> lastAnnounced = new HashMap<>();
  private final Map<String, Long> lastAnswered = new HashMap<>();
  /** Torrents this node announced lately: answers for them are reported even while the session is starting. */
  private final Map<String, Long> asked = new HashMap<>();
  /** Recently heard (torrent, peer) pairs, oldest first, for torrents this node may start serving later. */
  private final LinkedHashMap<String, Long> heard = new LinkedHashMap<>();
  private final Map<java.net.InetAddress, RateLimiter> perSource;
  private final List<Thread> readers = new ArrayList<>();
  private Runnable cancel;
  private volatile boolean closed;

  /**
   * Create the service.
   *
   * @param transports where to announce and listen (the IPv4 and IPv6 multicast groups, or a loopback network in tests)
   * @param listenPort the TCP port peers should connect to
   * @param served the torrents this node serves now
   * @param found told about every peer found
   * @param millis the clock
   * @param runner runs the periodic announcement
   * @param random makes the cookie
   */
  public LocalServiceDiscovery(List<LsdTransport> transports, IntSupplier listenPort,
      Supplier<Collection<byte[]>> served, Found found, LongSupplier millis, PeriodicRunner runner,
      RandomGenerator random) {
    this.transports = List.copyOf(transports);
    this.listenPort = listenPort;
    this.served = served;
    this.found = found;
    this.millis = millis;
    this.runner = runner;
    this.cookie = Long.toHexString(random.nextLong() | Long.MIN_VALUE);
    this.perSource = new java.util.HashMap<>();
  }

  /** Start listening and announcing periodically. */
  public synchronized void start() {
    if (closed || cancel != null) {
      return;
    }
    for (LsdTransport transport : transports) {
      readers.add(Thread.ofVirtual().name("lsd-receive").start(() -> receiveLoop(transport)));
    }
    cancel = runner.schedule(ANNOUNCE_MILLIS, this::announceAll);
  }

  /**
   * Announce one torrent now (a download or share just started), unless it was announced less than a minute ago.
   * Peers already heard announcing it are reported straight away.
   *
   * @param infoHash the torrent
   * @return true if an announcement went out
   */
  public boolean announce(byte[] infoHash) {
    if (closed) {
      return false;
    }
    synchronized (this) {
      asked.put(HexFormat.of().formatHex(infoHash), millis.getAsLong());
    }
    for (InetSocketAddress peer : heardFor(infoHash)) {
      found.found(infoHash.clone(), peer);
    }
    return send(List.of(infoHash), MIN_INTERVAL_MILLIS, lastAnnounced) > 0;
  }

  private void announceAll() {
    if (closed) {
      return;
    }
    List<byte[]> due = new ArrayList<>(served.get());
    for (int from = 0; from < due.size(); from += LsdMessage.MAX_HASHES) {
      send(due.subList(from, Math.min(due.size(), from + LsdMessage.MAX_HASHES)), MIN_INTERVAL_MILLIS,
          lastAnnounced);
    }
  }

  /**
   * Send the hashes not sent within the interval, as recorded in {@code last} (announcements and answers are timed
   * apart: an announcement made before a newcomer was listening must not hold back the answer it is asking for).
   * Returns how many went out.
   */
  private int send(List<byte[]> hashes, long interval, Map<String, Long> last) {
    List<byte[]> due = new ArrayList<>();
    long now = millis.getAsLong();
    synchronized (this) {
      if (last.size() > 4096) {
        last.values().removeIf(sent -> now - sent >= interval);
      }
      for (byte[] hash : hashes) {
        String key = HexFormat.of().formatHex(hash);
        Long sent = last.get(key);
        if (sent == null || now - sent >= interval) {
          last.put(key, now);
          due.add(hash);
        }
      }
    }
    if (due.isEmpty()) {
      return 0;
    }
    LsdMessage message = new LsdMessage(listenPort.getAsInt(), due, cookie);
    for (LsdTransport transport : transports) {
      try {
        transport.send(message.encode(transport.host()));
      } catch (IOException e) {
        logger.debug("Local discovery announcement through {} failed: {}", transport.host(), e.getMessage());
      }
    }
    return due.size();
  }

  private void receiveLoop(LsdTransport transport) {
    while (!closed) {
      LsdTransport.Received received;
      try {
        received = transport.receive();
      } catch (IOException e) {
        if (closed) {
          return;
        }
        logger.debug("Local discovery receive failed: {}", e.getMessage());
        continue;
      }
      if (received == null) {
        return;
      }
      try {
        handle(received);
      } catch (RuntimeException e) {
        logger.debug("Ignoring a local discovery datagram: {}", e.getMessage());
      }
    }
  }

  private void handle(LsdTransport.Received received) {
    Optional<LsdMessage> parsed = LsdMessage.parse(received.data(), received.length());
    if (parsed.isEmpty() || parsed.get().cookie().equals(cookie) || !allowed(received.source())) {
      return;
    }
    LsdMessage message = parsed.get();
    InetSocketAddress peer = new InetSocketAddress(received.source(), message.port());
    java.util.Set<String> servedNow = new java.util.HashSet<>();
    for (byte[] hash : served.get()) {
      servedNow.add(HexFormat.of().formatHex(hash));
    }
    List<byte[]> answer = new ArrayList<>();
    for (byte[] hash : message.infoHashes()) {
      String key = HexFormat.of().formatHex(hash);
      if (servedNow.contains(key)) {
        found.found(hash, peer);
        answer.add(hash);
      } else if (recentlyAsked(key)) {
        found.found(hash, peer);
        remember(key, peer);
      } else {
        remember(key, peer);
      }
    }
    if (!answer.isEmpty()) {
      send(answer, REPLY_INTERVAL_MILLIS, lastAnswered);
    }
  }

  private synchronized boolean allowed(java.net.InetAddress source) {
    if (perSource.size() >= MAX_SOURCES && !perSource.containsKey(source)) {
      perSource.clear();
    }
    return perSource.computeIfAbsent(source, s -> new RateLimiter(MAX_PER_SOURCE, 10_000, millis))
        .tryAcquire(source.getHostAddress());
  }

  private synchronized boolean recentlyAsked(String hash) {
    Long when = asked.get(hash);
    if (when == null) {
      return false;
    }
    if (millis.getAsLong() - when > MIN_INTERVAL_MILLIS) {
      asked.remove(hash);
      return false;
    }
    return true;
  }

  private synchronized void remember(String hash, InetSocketAddress peer) {
    String key = hash + "|" + peer.getAddress().getHostAddress() + "|" + peer.getPort();
    heard.remove(key);
    heard.put(key, millis.getAsLong());
    while (heard.size() > MAX_HEARD) {
      heard.remove(heard.keySet().iterator().next());
    }
  }

  private synchronized List<InetSocketAddress> heardFor(byte[] infoHash) {
    String prefix = HexFormat.of().formatHex(infoHash) + "|";
    long now = millis.getAsLong();
    List<InetSocketAddress> peers = new ArrayList<>();
    for (Map.Entry<String, Long> entry : heard.entrySet()) {
      if (entry.getKey().startsWith(prefix) && now - entry.getValue() <= HEARD_MILLIS) {
        String[] parts = entry.getKey().split("\\|");
        try {
          peers.add(new InetSocketAddress(java.net.InetAddress.getByName(parts[1]), Integer.parseInt(parts[2])));
        } catch (java.net.UnknownHostException e) {
          // a literal address never needs a lookup
          continue;
        }
      }
    }
    return peers;
  }

  @Override
  public void close() {
    Runnable stop;
    synchronized (this) {
      if (closed) {
        return;
      }
      closed = true;
      stop = cancel;
      cancel = null;
    }
    if (stop != null) {
      stop.run();
    }
    transports.forEach(LsdTransport::close);
  }
}
