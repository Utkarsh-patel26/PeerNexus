package com.example.jtorrent.tracker;

import java.util.Collections;
import java.util.List;

/**
 * Tracker announce response.
 */
public class AnnounceResponse {

  private final int interval;
  private final int minInterval;
  private final int leechers;
  private final int seeders;
  private final List<PeerEndpoint> peers;
  private final String failureReason;
  private final String warningMessage;

  public AnnounceResponse(int interval, int leechers, int seeders, List<PeerEndpoint> peers) {
    this(interval, 0, leechers, seeders, peers);
  }

  /**
   * Create a response that carries the tracker's {@code min interval}.
   *
   * @param interval    seconds between regular announces
   * @param minInterval seconds below which the client must not re-announce (0 if absent)
   * @param leechers    leecher count
   * @param seeders     seeder count
   * @param peers       peers
   */
  public AnnounceResponse(int interval, int minInterval, int leechers, int seeders,
      List<PeerEndpoint> peers) {
    this.minInterval = minInterval;
    this.interval = interval;
    this.leechers = leechers;
    this.seeders = seeders;
    this.peers = peers != null ? List.copyOf(peers) : Collections.emptyList();
    this.failureReason = null;
    this.warningMessage = null;
  }

  public AnnounceResponse(
      int interval,
      int leechers,
      int seeders,
      List<PeerEndpoint> peers,
      String warningMessage) {
    this(interval, 0, leechers, seeders, peers, warningMessage);
  }

  /**
   * Create a response with {@code min interval} and a warning message.
   *
   * @param interval       seconds between regular announces
   * @param minInterval    seconds below which the client must not re-announce
   * @param leechers       leecher count
   * @param seeders        seeder count
   * @param peers          peers
   * @param warningMessage tracker warning, may be null
   */
  public AnnounceResponse(
      int interval,
      int minInterval,
      int leechers,
      int seeders,
      List<PeerEndpoint> peers,
      String warningMessage) {
    this.interval = interval;
    this.minInterval = minInterval;
    this.leechers = leechers;
    this.seeders = seeders;
    this.peers = peers != null ? List.copyOf(peers) : Collections.emptyList();
    this.failureReason = null;
    this.warningMessage = warningMessage;
  }

  public AnnounceResponse(String failureReason) {
    this.interval = 0;
    this.minInterval = 0;
    this.leechers = 0;
    this.seeders = 0;
    this.peers = Collections.emptyList();
    this.failureReason = failureReason;
    this.warningMessage = null;
  }

  public boolean isFailure() {
    return failureReason != null;
  }

  public int interval() {
    return interval;
  }

  /**
   * Minimum announce interval requested by the tracker.
   *
   * @return seconds, 0 if the tracker sent none
   */
  public int minInterval() {
    return minInterval;
  }

  public int leechers() {
    return leechers;
  }

  public int seeders() {
    return seeders;
  }

  public List<PeerEndpoint> peers() {
    return peers;
  }

  public String failureReason() {
    return failureReason;
  }

  public String warningMessage() {
    return warningMessage;
  }

  @Override
  public String toString() {
    if (isFailure()) {
      return "AnnounceResponse{failure=" + failureReason + "}";
    }
    return "AnnounceResponse{"
        + "interval="
        + interval
        + ", leechers="
        + leechers
        + ", seeders="
        + seeders
        + ", peers="
        + peers.size()
        + "}";
  }
}
