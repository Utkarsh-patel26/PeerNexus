package com.example.jtorrent.share;

import java.nio.file.Path;
import java.util.List;

/** A file or folder that is being shared from where it is. */
public final class Share {

  private final String infoHash;
  private final Path root;
  private final Path torrentFile;
  private final long totalBytes;
  private final List<String> warnings;
  private volatile ShareStatus status;
  private volatile byte[] contentKey;
  private volatile Path cache;
  private volatile ShareTerms terms = ShareTerms.NONE;
  private final java.util.Set<String> finishedBy = java.util.concurrent.ConcurrentHashMap.newKeySet();
  // Keep only the aggregate across restarts so peer addresses stay in memory.
  private volatile int priorFinished;

  Share(String infoHash, Path root, Path torrentFile, long totalBytes, List<String> warnings, ShareStatus status) {
    this.infoHash = infoHash;
    this.root = root;
    this.torrentFile = torrentFile;
    this.totalBytes = totalBytes;
    this.warnings = warnings;
    this.status = status;
  }

  /** The info hash in lower-case hex. */
  public String infoHash() {
    return infoHash;
  }

  /** The file or folder the user picked, where it stays. */
  public Path root() {
    return root;
  }

  /** The .torrent kept in the state directory. */
  public Path torrentFile() {
    return torrentFile;
  }

  public long totalBytes() {
    return totalBytes;
  }

  /** What was left out (symbolic links, empty folders). */
  public List<String> warnings() {
    return warnings;
  }

  public ShareStatus status() {
    return status;
  }

  /** When the share stops by itself. */
  public ShareTerms terms() {
    return terms;
  }

  void terms(ShareTerms terms) {
    this.terms = terms;
  }

  void restoreFinished(int count) {
    priorFinished = Math.max(0, count);
  }

  int finishedCount() {
    return (int) Math.min(Integer.MAX_VALUE, (long) priorFinished + finishedBy.size());
  }

  void resetFinished() {
    priorFinished = 0;
    finishedBy.clear();
  }

  /** Addresses counted during this run. */
  java.util.Set<String> finishedBy() {
    return finishedBy;
  }

  /** True when the content is shared encrypted. */
  public boolean isPrivate() {
    return contentKey != null;
  }

  /** The key of a private share (it goes into the link and nowhere else), or null. */
  public byte[] contentKey() {
    byte[] key = contentKey;
    return key == null ? null : key.clone();
  }

  /** The folder holding the encrypted copy of a private share, or null. */
  public Path cache() {
    return cache;
  }

  void privateData(byte[] key, Path cache) {
    this.contentKey = key == null ? null : key.clone();
    this.cache = cache;
  }

  void status(ShareStatus status) {
    this.status = status;
  }
}
