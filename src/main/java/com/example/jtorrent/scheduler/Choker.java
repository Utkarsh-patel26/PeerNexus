package com.example.jtorrent.scheduler;

import com.example.jtorrent.logging.Logger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.random.RandomGenerator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * The BEP 3 choking algorithm: tit-for-tat with one optimistic unchoke.
 *
 * <p>Every round the {@code uploadSlots} interested peers that are best for us are unchoked: while downloading those that
 * send us data fastest, while seeding those that take data from us fastest. A peer that unchoked us but has sent no data for
 * 60 s ("snubbed") does not get a regular slot. One more interested peer is unchoked optimistically, rotated every 30 s;
 * peers connected within the last 30 s are preferred for it. The caller runs a round every 10 s.
 */
public class Choker {

  public static final int DEFAULT_UPLOAD_SLOTS = 4;
  public static final long OPTIMISTIC_UNCHOKE_INTERVAL_MS = 30000;
  public static final long CHOKE_INTERVAL_MS = 10000;
  public static final long SNUB_AFTER_MS = 60000;

  private volatile int uploadSlots;
  private final Map<String, PeerStats> peerStats;
  private final Set<String> unchokedPeers;
  private final Set<String> regularPeers;
  private String optimisticUnchokedPeer;
  private long lastOptimisticRotation;
  private final java.util.function.LongSupplier clock;
  private final RandomGenerator random;
  private final Logger logger;

  public Choker() {
    this(DEFAULT_UPLOAD_SLOTS, Logger.getLogger("Choker"));
  }

  public Choker(int uploadSlots) {
    this(uploadSlots, Logger.getLogger("Choker"));
  }

  public Choker(int uploadSlots, Logger logger) {
    this(uploadSlots, logger, System::currentTimeMillis, new Random());
  }

  /**
   * Create a choker with injectable time and randomness.
   *
   * @param uploadSlots number of regular unchoke slots (at least 1)
   * @param logger logger
   * @param clock millisecond time source, also used for the statistics of the peers it creates
   * @param random source of the optimistic unchoke choice
   */
  public Choker(int uploadSlots, Logger logger, java.util.function.LongSupplier clock, RandomGenerator random) {
    this.uploadSlots = Math.max(1, uploadSlots);
    this.peerStats = new ConcurrentHashMap<>();
    this.unchokedPeers = new HashSet<>();
    this.regularPeers = new HashSet<>();
    this.clock = clock;
    this.lastOptimisticRotation = clock.getAsLong();
    this.random = random;
    this.logger = logger;
  }

  public PeerStats addPeer(String peerId) {
    PeerStats stats = new PeerStats(peerId, null, clock);
    peerStats.put(peerId, stats);
    return stats;
  }

  /**
   * Remove a peer from tracking.
   *
   * @param peerId the peer identifier
   */
  public void removePeer(String peerId) {
    peerStats.remove(peerId);
    unchokedPeers.remove(peerId);
    if (peerId.equals(optimisticUnchokedPeer)) {
      optimisticUnchokedPeer = null;
    }
  }

  /**
   * Get peer statistics.
   *
   * @param peerId the peer identifier
   * @return peer stats or null
   */
  public PeerStats getPeerStats(String peerId) {
    return peerStats.get(peerId);
  }

  /**
   * Get all peer statistics.
   *
   * @return map of peer ID to stats
   */
  public Map<String, PeerStats> getAllPeerStats() {
    return new ConcurrentHashMap<>(peerStats);
  }

  /**
   * Update rates for all peers.
   *
   * @param windowMillis time window for rate calculation
   */
  public void updateAllRates(long windowMillis) {
    for (PeerStats stats : peerStats.values()) {
      stats.updateRates(windowMillis);
    }
  }

  /**
   * Run one round while downloading.
   *
   * @return peer IDs that should be unchoked
   */
  /**
   * How many peers to upload to at once for a given upload capacity: the square root of 0.6 per kB/s, the long-used rule
   * of thumb, so that each of them gets a useful share of the bandwidth instead of a trickle.
   *
   * @param uploadBytesPerSec the upload capacity, measured
   * @param minimum the fewest slots (the configured number)
   * @return the number of regular slots, at most 50
   */
  public static int slotsForRate(double uploadBytesPerSec, int minimum) {
    int byRate = (int) Math.floor(Math.sqrt(0.6 * Math.max(0, uploadBytesPerSec) / 1024.0));
    return Math.min(50, Math.max(Math.max(1, minimum), byRate));
  }

  /**
   * Change the number of regular upload slots from the next round on.
   *
   * @param slots number of slots (at least 1)
   */
  public void setUploadSlots(int slots) {
    this.uploadSlots = Math.max(1, slots);
  }

  public Set<String> runChokingAlgorithm() {
    return runChokingAlgorithm(false);
  }

  /**
   * Run one choking round.
   *
   * @param seeding true when we have the whole torrent (rank by what peers take from us)
   * @return peer IDs that should be unchoked
   */
  public synchronized Set<String> runChokingAlgorithm(boolean seeding) {
    long now = clock.getAsLong();
    List<PeerStats> interested = peerStats.values().stream().filter(PeerStats::isPeerInterested)
        .collect(Collectors.toList());

    Comparator<PeerStats> byRate = seeding
        ? Comparator.comparingDouble(PeerStats::getUploadRateBytesPerSec).reversed()
        : Comparator.comparingDouble(PeerStats::getDownloadRateBytesPerSec).reversed();
    List<PeerStats> ranked = interested.stream().filter(p -> seeding || !isSnubbed(p, now)).sorted(byRate)
        .collect(Collectors.toList());

    Set<String> regular = new HashSet<>();
    for (int i = 0; i < Math.min(uploadSlots, ranked.size()); i++) {
      regular.add(ranked.get(i).getPeerId());
    }

    boolean rotate = now - lastOptimisticRotation >= OPTIMISTIC_UNCHOKE_INTERVAL_MS;
    boolean valid = optimisticUnchokedPeer != null && interested.stream()
        .anyMatch(p -> p.getPeerId().equals(optimisticUnchokedPeer) && !regular.contains(p.getPeerId()));
    if (rotate || !valid) {
      String previous = optimisticUnchokedPeer;
      List<PeerStats> candidates = interested.stream().filter(p -> !regular.contains(p.getPeerId()))
          .collect(Collectors.toList());
      if (candidates.size() > 1 && previous != null && rotate) {
        candidates.removeIf(p -> p.getPeerId().equals(previous));
      }
      List<PeerStats> fresh = candidates.stream()
          .filter(p -> now - p.getConnectionStartTime() < OPTIMISTIC_UNCHOKE_INTERVAL_MS).collect(Collectors.toList());
      List<PeerStats> pool = !fresh.isEmpty() && fresh.size() < candidates.size() ? fresh : candidates;
      optimisticUnchokedPeer = pool.isEmpty() ? null : pool.get(random.nextInt(pool.size())).getPeerId();
      if (rotate || optimisticUnchokedPeer != null) {
        lastOptimisticRotation = now;
      }
    }

    Set<String> unchoke = new HashSet<>(regular);
    if (optimisticUnchokedPeer != null) {
      unchoke.add(optimisticUnchokedPeer);
    }
    for (PeerStats stats : peerStats.values()) {
      stats.setChoked(!unchoke.contains(stats.getPeerId()));
    }
    regularPeers.clear();
    regularPeers.addAll(regular);
    unchokedPeers.clear();
    unchokedPeers.addAll(unchoke);
    logger.debug("[CHOKER] %d peers, %d interested, regular %s, optimistic %s", peerStats.size(), interested.size(),
        regular, optimisticUnchokedPeer);
    return new HashSet<>(unchoke);
  }

  /** A peer that unchoked us and has sent no data for 60 s since it did (or since we connected). */
  private boolean isSnubbed(PeerStats peer, long now) {
    if (peer.isPeerChoked() || !peer.isInterested()) {
      return false;
    }
    long lastData = Math.max(peer.getLastDownloadTime(), peer.getPeerUnchokedUsAt());
    return now - lastData >= SNUB_AFTER_MS;
  }

  /**
   * The peers holding regular (rate based) slots after the last round.
   *
   * @return peer IDs
   */
  public synchronized Set<String> getRegularUnchokedPeers() {
    return new HashSet<>(regularPeers);
  }

  /**
   * Get currently unchoked peers.
   *
   * @return set of unchoked peer IDs
   */
  public Set<String> getUnchokedPeers() {
    return new HashSet<>(unchokedPeers);
  }

  /**
   * Get the optimistically unchoked peer.
   *
   * @return peer ID or null
   */
  public String getOptimisticUnchokedPeer() {
    return optimisticUnchokedPeer;
  }

  /**
   * Set optimistic unchoked peer (for testing).
   *
   * @param peerId the peer ID
   */
  public void setOptimisticUnchokedPeer(String peerId) {
    this.optimisticUnchokedPeer = peerId;
  }

  /**
   * Get number of upload slots.
   *
   * @return upload slots
   */
  public int getUploadSlots() {
    return uploadSlots;
  }

  /**
   * Get number of active uploads (unchoked interested peers).
   *
   * @return count
   */
  public int getActiveUploadCount() {
    return (int) unchokedPeers.stream()
        .filter(id -> {
          PeerStats stats = peerStats.get(id);
          return stats != null && stats.isPeerInterested();
        })
        .count();
  }

  /**
   * Get total upload rate across all peers.
   *
   * @return bytes per second
   */
  public double getTotalUploadRate() {
    return peerStats.values().stream()
        .mapToDouble(PeerStats::getUploadRateBytesPerSec)
        .sum();
  }

  /**
   * Get total download rate across all peers.
   *
   * @return bytes per second
   */
  public double getTotalDownloadRate() {
    return peerStats.values().stream()
        .mapToDouble(PeerStats::getDownloadRateBytesPerSec)
        .sum();
  }

  /**
   * Get number of connected peers.
   *
   * @return peer count
   */
  public int getPeerCount() {
    return peerStats.size();
  }

  /**
   * Force optimistic unchoke rotation (for testing).
   */
  public void forceOptimisticRotation() {
    lastOptimisticRotation = 0;
  }

  @Override
  public String toString() {
    return String.format(
        "Choker[slots=%d, peers=%d, unchoked=%d, up=%.1f KB/s, down=%.1f KB/s]",
        uploadSlots,
        peerStats.size(),
        unchokedPeers.size(),
        getTotalUploadRate() / 1024.0,
        getTotalDownloadRate() / 1024.0);
  }
}
