package com.example.jtorrent.persistence;

import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.BencodeParser;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

/**
 * Persistent download state that can be saved and resumed.
 * Tracks which pieces have been completed and download progress.
 */
public class DownloadState {

  private final byte[] infoHash;
  private final String torrentName;
  private final long totalBytes;
  private final int pieceCount;
  private final BitSet completedPieces;
  private final String stateFileName;
  private final java.util.concurrent.locks.ReentrantLock checkpointLock = new java.util.concurrent.locks.ReentrantLock();
  private long revision;
  private long savedRevision = -1;
  private Path savedTarget;
  private long downloadedBytes;
  private long uploadedBytes;
  private long addedTime;
  private long completedTime;
  private DownloadStatus status;

  // Fast resume additional fields
  private String savePath;
  private String layout; // "rooted" or "legacy"; null in states written before the root folder existed
  private Map<Integer, BitSet> partialBlocks; // pieceIndex -> received blocks
  private boolean adoptionPending;
  private int[] filePriorities; // Per-file priority (0=skip, 1=low, 2=normal, 3=high)
  private long lastActiveTime;
  private long seedingTime; // Total time spent seeding

  /**
   * Download status.
   */
  public enum DownloadStatus {
    DOWNLOADING,
    SEEDING,
    PAUSED,
    ERROR,
    COMPLETED
  }

  /**
   * Create a new download state.
   *
   * @param infoHash    torrent info hash
   * @param torrentName torrent name
   * @param totalBytes  total size
   * @param pieceCount  number of pieces
   */
  public DownloadState(byte[] infoHash, String torrentName, long totalBytes, int pieceCount) {
    this.infoHash = infoHash.clone();
    this.stateFileName = java.util.HexFormat.of().formatHex(this.infoHash) + ".state";
    this.torrentName = torrentName;
    this.totalBytes = totalBytes;
    this.pieceCount = pieceCount;
    this.completedPieces = new BitSet();
    this.downloadedBytes = 0;
    this.uploadedBytes = 0;
    this.addedTime = System.currentTimeMillis();
    this.completedTime = 0;
    this.status = DownloadStatus.DOWNLOADING;
    this.partialBlocks = new HashMap<>();
    this.lastActiveTime = System.currentTimeMillis();
    this.seedingTime = 0;
  }

  /**
   * Mark a piece as completed.
   *
   * @param pieceIndex piece index
   */
  public synchronized void markPieceComplete(int pieceIndex) {
    if (!completedPieces.get(pieceIndex)) {
      completedPieces.set(pieceIndex);
      revision++;
    }
  }

  /** Account for a verified piece once, even if several hash workers finish at the same time. */
  public synchronized void recordVerifiedPiece(int pieceIndex, int bytes) {
    if (!completedPieces.get(pieceIndex)) {
      completedPieces.set(pieceIndex);
      revision++;
      downloadedBytes += bytes;
    }
  }

  /**
   * Forget that a piece was completed (its data on disk turned out to be damaged or missing).
   *
   * @param pieceIndex piece index
   */
  public synchronized void markPieceMissing(int pieceIndex) {
    if (completedPieces.get(pieceIndex)) {
      completedPieces.clear(pieceIndex);
      revision++;
    }
  }

  /**
   * Check if a piece is complete.
   *
   * @param pieceIndex piece index
   * @return true if complete
   */
  public synchronized boolean isPieceComplete(int pieceIndex) {
    return completedPieces.get(pieceIndex);
  }

  /**
   * Get number of completed pieces.
   *
   * @return completed piece count
   */
  public synchronized int getCompletedPieceCount() {
    return completedPieces.cardinality();
  }

  /**
   * Get download progress (0.0 to 1.0).
   * Uses completed pieces for accurate progress tracking,
   * falling back to bytes-based progress if piece tracking isn't available.
   *
   * @return progress percentage
   */
  public synchronized double getProgress() {
    // Primary: use piece-based progress
    if (pieceCount > 0) {
      double pieceProgress = (double) completedPieces.cardinality() / pieceCount;
      if (pieceProgress > 0) {
        return pieceProgress;
      }
    }
    // Fallback: use bytes-based progress if pieces aren't being tracked
    // This provides smoother progress during initial download
    if (totalBytes > 0 && downloadedBytes > 0) {
      return Math.min(1.0, (double) downloadedBytes / totalBytes);
    }
    return 0.0;
  }

  /**
   * Check if download is complete.
   *
   * @return true if all pieces downloaded
   */
  public synchronized boolean isComplete() {
    return completedPieces.cardinality() == pieceCount;
  }

  /**
   * Save state to file.
   *
   * @param stateFile path to state file
   * @throws IOException if save fails
   */
  public void save(Path stateFile) throws IOException {
    checkpoint(stateFile, false);
  }

  /** Periodic saves may skip a successful, unchanged checkpoint. Explicit saves always replace it. */
  public boolean saveIfChanged(Path stateFile) throws IOException {
    return checkpoint(stateFile, true);
  }

  private boolean checkpoint(Path stateFile, boolean onlyChanges) throws IOException {
    Path target = stateFile.toAbsolutePath();
    checkpointLock.lock();
    try {
      // Serialize writers, but let piece verification and stats advance while the filesystem is busy.
      boolean exists = hasCheckpoint(target) && onlyChanges && target.equals(savedTarget);
      long captured;
      byte[] encoded;
      synchronized (this) {
        if (exists && savedRevision == revision) {
          return false;
        }
        captured = revision;
        encoded = encodeSnapshot();
      }
      replace(target, encoded);
      savedTarget = target;
      savedRevision = captured;
      return true;
    } finally {
      checkpointLock.unlock();
    }
  }

  private byte[] encodeSnapshot() throws IOException {
    Map<String, Object> state = new HashMap<>();

    // Basic info
    state.put("infoHash", infoHash);
    state.put("torrentName", torrentName);
    state.put("totalBytes", totalBytes);
    state.put("pieceCount", (long) pieceCount);
    if (adoptionPending) {
      state.put("adoptionPending", 1L);
    }

    // Progress
    state.put("completedPieces", completedPieces.toByteArray());
    state.put("downloadedBytes", downloadedBytes);
    state.put("uploadedBytes", uploadedBytes);

    // Timestamps
    state.put("addedTime", addedTime);
    state.put("completedTime", completedTime);
    state.put("status", status.name());

    // Fast resume fields
    if (savePath != null) {
      state.put("savePath", savePath);
    }
    if (layout != null) {
      state.put("layout", layout);
    }
    state.put("lastActiveTime", lastActiveTime);
    state.put("seedingTime", seedingTime);

    // File priorities
    if (filePriorities != null) {
      StringBuilder fpStr = new StringBuilder();
      for (int fp : filePriorities) {
        if (fpStr.length() > 0) {
          fpStr.append(",");
        }
        fpStr.append(fp);
      }
      state.put("filePriorities", fpStr.toString());
    }

    try {
      return BencodeParser.encode(state);
    } catch (BencodeException e) {
      throw new IOException("Failed to encode state", e);
    }
  }

  /** Only a missing file means a fresh start. Inaccessible files and links must not be replaced. */
  public static boolean hasCheckpoint(Path target) throws IOException {
    try {
      BasicFileAttributes attributes = Files.readAttributes(target, BasicFileAttributes.class,
          LinkOption.NOFOLLOW_LINKS);
      if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
        throw new IOException("Expected a regular resume file at " + target);
      }
      return true;
    } catch (NoSuchFileException absent) {
      return false;
    }
  }

  private static void replace(Path target, byte[] encoded) throws IOException {
    Path temporary = Files.createTempFile(target.getParent(), ".resume-", ".tmp");
    try {
      try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
        ByteBuffer buffer = ByteBuffer.wrap(encoded);
        while (buffer.hasRemaining()) {
          channel.write(buffer);
        }
        channel.force(true);
      }
      // Never remove a valid checkpoint first on filesystems without atomic replacement.
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException failure) {
      try {
        Files.deleteIfExists(temporary);
      } catch (IOException cleanup) {
        failure.addSuppressed(cleanup);
      }
      throw failure;
    }
  }

  /**
   * Load state from file.
   *
   * @param stateFile path to state file
   * @return loaded download state
   * @throws IOException if load fails
   */
  @SuppressWarnings("unchecked")
  public static DownloadState load(Path stateFile) throws IOException {
    try {
      byte[] data;
      try (var input = Files.newInputStream(stateFile, LinkOption.NOFOLLOW_LINKS)) {
        data = input.readAllBytes();
      }
      BencodeParser parser = new BencodeParser(data);
      Map<String, Object> state = (Map<String, Object>) parser.parse();

      // Basic info
      byte[] infoHash = (byte[]) state.get("infoHash");
      String torrentName = new String((byte[]) state.get("torrentName"));
      long totalBytes = (Long) state.get("totalBytes");
      int pieceCount = Math.toIntExact((Long) state.get("pieceCount"));
      if (pieceCount < 0 || totalBytes < 0) {
        throw new IOException("Invalid resume dimensions");
      }

      DownloadState downloadState = new DownloadState(infoHash, torrentName, totalBytes, pieceCount);

      downloadState.adoptionPending = Long.valueOf(1).equals(state.get("adoptionPending"));

      // Progress
      byte[] completedPiecesBytes = (byte[]) state.get("completedPieces");
      downloadState.completedPieces.or(BitSet.valueOf(completedPiecesBytes));
      if (downloadState.completedPieces.length() > pieceCount) {
        throw new IOException("Saved pieces exceed the torrent size");
      }
      downloadState.downloadedBytes = (Long) state.get("downloadedBytes");
      downloadState.uploadedBytes = (Long) state.get("uploadedBytes");

      // Timestamps
      downloadState.addedTime = (Long) state.get("addedTime");
      downloadState.completedTime = (Long) state.get("completedTime");

      // Status
      String statusStr = new String((byte[]) state.get("status"));
      downloadState.status = DownloadStatus.valueOf(statusStr);

      // Fast resume fields (optional)
      Object savePathObj = state.get("savePath");
      if (savePathObj instanceof byte[]) {
        downloadState.savePath = new String((byte[]) savePathObj);
      }

      Object layoutObj = state.get("layout");
      if (layoutObj instanceof byte[]) {
        downloadState.layout = new String((byte[]) layoutObj);
      }

      Object lastActiveObj = state.get("lastActiveTime");
      if (lastActiveObj instanceof Long) {
        downloadState.lastActiveTime = (Long) lastActiveObj;
      }

      Object seedingTimeObj = state.get("seedingTime");
      if (seedingTimeObj instanceof Long) {
        downloadState.seedingTime = (Long) seedingTimeObj;
      }

      // File priorities
      Object fpObj = state.get("filePriorities");
      if (fpObj instanceof byte[]) {
        String fpStr = new String((byte[]) fpObj);
        String[] parts = fpStr.split(",");
        downloadState.filePriorities = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
          downloadState.filePriorities[i] = Integer.parseInt(parts[i].trim());
        }
      }

      return downloadState;
    } catch (BencodeException | ClassCastException | NullPointerException | IllegalArgumentException
        | ArithmeticException e) {
      throw new IOException("Failed to decode state", e);
    }
  }

  /**
   * Get state file name for this torrent.
   *
   * @return state file name
   */
  public String getStateFileName() {
    return stateFileName;
  }

  // Getters and setters

  /**
   * Whether this is the state of a torrent.
   *
   * @param hash its info hash
   * @param pieces how many pieces it has
   * @param bytes how long it is
   * @return true when all three are the same
   */
  public synchronized boolean belongsTo(byte[] hash, int pieces, long bytes) {
    return java.util.Arrays.equals(infoHash, hash) && getPieceCount() == pieces && getTotalBytes() == bytes;
  }

  /** What the saved data is called and how it is laid out, read at one moment. */
  public record Payload(String layout, String name, long bytes) {
  }

  /**
   * Where the saved data is.
   *
   * @return its layout (null for the old one), name and length
   */
  public synchronized Payload payload() {
    return new Payload(getLayout(), getTorrentName(), getTotalBytes());
  }

  public synchronized byte[] getInfoHash() {
    return infoHash.clone();
  }

  public synchronized String getTorrentName() {
    return torrentName;
  }

  public synchronized long getTotalBytes() {
    return totalBytes;
  }

  public synchronized int getPieceCount() {
    return pieceCount;
  }

  public synchronized BitSet getCompletedPieces() {
    return (BitSet) completedPieces.clone();
  }

  public synchronized long getDownloadedBytes() {
    return downloadedBytes;
  }

  public synchronized void setDownloadedBytes(long downloadedBytes) {
    if (this.downloadedBytes != downloadedBytes) {
      revision++;
      this.downloadedBytes = downloadedBytes;
    }
  }

  public synchronized long getUploadedBytes() {
    return uploadedBytes;
  }

  public synchronized void setUploadedBytes(long uploadedBytes) {
    if (this.uploadedBytes != uploadedBytes) {
      revision++;
      this.uploadedBytes = uploadedBytes;
    }
  }

  public synchronized long getAddedTime() {
    return addedTime;
  }

  public synchronized long getCompletedTime() {
    return completedTime;
  }

  public synchronized void setCompletedTime(long completedTime) {
    if (this.completedTime != completedTime) {
      revision++;
      this.completedTime = completedTime;
    }
  }

  /**
   * Get the current download status.
   *
   * @return download status
   */
  public synchronized DownloadStatus getStatus() {
    return status;
  }

  public synchronized void setStatus(DownloadStatus status) {
    if (this.status != status || (status == DownloadStatus.COMPLETED && completedTime == 0)) {
      revision++;
    }
    this.status = status;
    if (status == DownloadStatus.COMPLETED && completedTime == 0) {
      completedTime = System.currentTimeMillis();
    }
  }

  // Fast resume getters and setters

  public synchronized String getSavePath() {
    return savePath;
  }

  public synchronized void setSavePath(String savePath) {
    if (!java.util.Objects.equals(this.savePath, savePath)) {
      revision++;
      this.savePath = savePath;
    }
  }

  /** The on-disk layout recorded for this torrent, or null when a state written by an older version has none. */
  public synchronized String getLayout() {
    return layout;
  }

  public synchronized void setLayout(String layout) {
    if (!java.util.Objects.equals(this.layout, layout)) {
      revision++;
      this.layout = layout;
    }
  }

  public synchronized long getLastActiveTime() {
    return lastActiveTime;
  }

  public synchronized void setLastActiveTime(long lastActiveTime) {
    if (this.lastActiveTime != lastActiveTime) {
      revision++;
      this.lastActiveTime = lastActiveTime;
    }
  }

  public synchronized long getSeedingTime() {
    return seedingTime;
  }

  public synchronized void setSeedingTime(long seedingTime) {
    if (this.seedingTime != seedingTime) {
      revision++;
      this.seedingTime = seedingTime;
    }
  }

  public synchronized void addSeedingTime(long delta) {
    revision++;
    this.seedingTime += delta;
  }

  public synchronized boolean isAdoptionPending() {
    return adoptionPending;
  }

  /** A first selection saved before storage opened must still check pre-existing payload on restart. */
  public synchronized void setAdoptionPending(boolean pending) {
    if (adoptionPending != pending) {
      adoptionPending = pending;
      revision++;
    }
  }

  public synchronized int[] getFilePriorities() {
    return filePriorities == null ? null : filePriorities.clone();
  }

  public synchronized void setFilePriorities(int[] filePriorities) {
    revision++;
    this.filePriorities = filePriorities == null ? null : filePriorities.clone();
  }

  public synchronized int getFilePriority(int fileIndex) {
    if (filePriorities == null || fileIndex >= filePriorities.length) {
      return 2; // NORMAL by default
    }
    return filePriorities[fileIndex];
  }

  public synchronized void setFilePriority(int fileIndex, int priority) {
    if (filePriorities == null) {
      filePriorities = new int[fileIndex + 1];
      java.util.Arrays.fill(filePriorities, 2); // NORMAL
    } else if (fileIndex >= filePriorities.length) {
      int[] newPriorities = new int[fileIndex + 1];
      System.arraycopy(filePriorities, 0, newPriorities, 0, filePriorities.length);
      java.util.Arrays.fill(newPriorities, filePriorities.length, newPriorities.length, 2);
      filePriorities = newPriorities;
    }
    revision++;
    filePriorities[fileIndex] = priority;
  }

  /**
   * Mark partial block progress for a piece.
   *
   * @param pieceIndex the piece index
   * @param blockIndex the block index within the piece
   */
  public synchronized void markPartialBlock(int pieceIndex, int blockIndex) {
    if (partialBlocks == null) {
      partialBlocks = new HashMap<>();
    }
    partialBlocks.computeIfAbsent(pieceIndex, k -> new BitSet()).set(blockIndex);
  }

  /**
   * Get partial blocks for a piece.
   *
   * @param pieceIndex the piece index
   * @return bitset of received blocks, or null if none
   */
  public synchronized BitSet getPartialBlocks(int pieceIndex) {
    BitSet blocks = partialBlocks == null ? null : partialBlocks.get(pieceIndex);
    return blocks == null ? null : (BitSet) blocks.clone();
  }

  /**
   * Clear partial blocks for a piece (after verification).
   *
   * @param pieceIndex the piece index
   */
  public synchronized void clearPartialBlocks(int pieceIndex) {
    if (partialBlocks != null) {
      partialBlocks.remove(pieceIndex);
    }
  }

  /**
   * Update last active time to now.
   */
  public synchronized void touch() {
    setLastActiveTime(System.currentTimeMillis());
  }

  @Override
  public synchronized String toString() {
    return String.format("DownloadState[%s: %.1f%% (%d/%d pieces), status=%s]",
        torrentName, getProgress() * 100, getCompletedPieceCount(), pieceCount, status);
  }
}
