package com.example.jtorrent.storage;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Piece state tracking, rarest-first selection, and block allocation.
 */
public final class PieceManager {

  public static final int BLOCK_SIZE = 16384;

  private static final int ENDGAME_THRESHOLD = 10;

  private final Random random = new Random();
  private final Map<Integer, java.util.concurrent.CompletableFuture<Void>> completionFutures =
      new ConcurrentHashMap<>();
  private volatile BitSet priorityPieces = new BitSet();
  private volatile int[] pieceLevels;
  /** The pieces of each wanted level, highest level first, so that the level to choose from is found without a scan. */
  private volatile BitSet[] levelSets = new BitSet[0];
  /** Pieces that are not complete: kept up to date by {@link #setPieceState}. */
  private final BitSet incomplete;
  private int completedCount;
  private int downloadingCount;

  private final int pieceCount;
  private final int pieceLength;
  private final long totalLength;
  private final PieceState[] pieceStates;
  private final BitSet[] pieceBlockMaps;
  private final int[] pieceAvailability;
  private final Map<String, BitSet> peerBitfields;
  private final ReadWriteLock lock = new ReentrantReadWriteLock();

  public PieceManager(int pieceCount, int pieceLength, long totalLength) {
    this.pieceCount = pieceCount;
    this.pieceLength = pieceLength;
    this.totalLength = totalLength;
    this.pieceStates = new PieceState[pieceCount];
    this.pieceBlockMaps = new BitSet[pieceCount];
    this.pieceAvailability = new int[pieceCount];
    this.peerBitfields = new ConcurrentHashMap<>();
    this.incomplete = new BitSet(pieceCount);
    this.incomplete.set(0, pieceCount);

    // Initialize all pieces as missing
    for (int i = 0; i < pieceCount; i++) {
      pieceStates[i] = PieceState.MISSING;
      pieceBlockMaps[i] = new BitSet(getBlockCount(i));
    }
  }

  public int getBlockCount(int pieceIndex) {
    int length = getPieceLength(pieceIndex);
    return (length + BLOCK_SIZE - 1) / BLOCK_SIZE;
  }

  /** Returns actual length of piece (last piece may be smaller). */
  public int getPieceLength(int pieceIndex) {
    if (pieceIndex < 0 || pieceIndex >= pieceCount) {
      throw new IllegalArgumentException("Invalid piece index: " + pieceIndex);
    }

    if (pieceIndex == pieceCount - 1) {
      // Last piece may be smaller
      long remaining = totalLength - ((long) pieceIndex * pieceLength);
      return (int) remaining;
    }
    return pieceLength;
  }

  /**
   * A future that completes when the piece is complete (already completed if it is). A piece that is reset to missing
   * after completing gets a new, pending future the next time someone asks.
   *
   * @param pieceIndex piece
   * @return future
   */
  public java.util.concurrent.CompletableFuture<Void> whenComplete(int pieceIndex) {
    lock.writeLock().lock();
    try {
      if (pieceStates[pieceIndex] == PieceState.COMPLETE) {
        return java.util.concurrent.CompletableFuture.completedFuture(null);
      }
      return completionFutures.computeIfAbsent(pieceIndex, k -> new java.util.concurrent.CompletableFuture<>());
    } finally {
      lock.writeLock().unlock();
    }
  }

  /**
   * Pieces to download before any others, for example the ones a media player is waiting for. An empty set clears it.
   *
   * @param pieces pieces wanted first (copied)
   */
  public void setPriorityPieces(BitSet pieces) {
    this.priorityPieces = pieces == null ? new BitSet() : (BitSet) pieces.clone();
  }

  /**
   * How much each piece is wanted: 0 never download, 1 low, 2 normal, 3 high. Higher levels are requested first and a
   * level 0 piece is never requested and does not hold up completion. Null makes every piece normal.
   *
   * @param levels one level per piece (copied), or null
   */
  public void setPieceLevels(int[] levels) {
    if (levels != null && levels.length != pieceCount) {
      throw new IllegalArgumentException("Expected " + pieceCount + " levels but got " + levels.length);
    }
    java.util.TreeMap<Integer, BitSet> byLevel = new java.util.TreeMap<>(java.util.Comparator.reverseOrder());
    if (levels != null) {
      for (int i = 0; i < pieceCount; i++) {
        if (levels[i] > 0) {
          byLevel.computeIfAbsent(levels[i], level -> new BitSet(pieceCount)).set(i);
        }
      }
    }
    this.levelSets = byLevel.values().toArray(new BitSet[0]);
    this.pieceLevels = levels == null ? null : levels.clone();
  }

  /**
   * Whether the piece is wanted (not set to "never download").
   *
   * @param piece piece index
   * @return true if it is wanted
   */
  public boolean isWanted(int piece) {
    return wanted(piece);
  }

  private boolean wanted(int piece) {
    int[] levels = pieceLevels;
    return levels == null || levels[piece] > 0;
  }

  /**
   * The pieces to choose a new one from: those the peer has that are not complete, of the highest level that has any
   * (a level 0 piece is never chosen), without the ones in {@code exclude}. Built with word-wide set operations, so the
   * cost does not depend on how many pieces the torrent has.
   */
  private BitSet candidates(BitSet peerBitfield, BitSet exclude) {
    lock.readLock().lock();
    try {
      BitSet base = (BitSet) peerBitfield.clone();
      base.and(incomplete);
      if (pieceLevels == null) {
        if (exclude != null) {
          base.andNot(exclude);
        }
        return base;
      }
      for (BitSet level : levelSets) { // highest level first; a lower level waits until the higher ones are complete
        BitSet chosen = (BitSet) level.clone();
        chosen.and(base);
        if (!chosen.isEmpty()) {
          if (exclude != null) {
            chosen.andNot(exclude);
          }
          return chosen;
        }
      }
      return new BitSet();
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * The pieces currently wanted first.
   *
   * @return copy of the priority set
   */
  public BitSet getPriorityPieces() {
    return (BitSet) priorityPieces.clone();
  }

  /**
   * Priority pieces a peer can supply that are not complete yet, lowest index first.
   *
   * @param peerBitfield the peer's pieces
   * @return candidates in the order they should be requested
   */
  public List<Integer> getPriorityCandidates(BitSet peerBitfield) {
    List<Integer> candidates = new ArrayList<>();
    BitSet wanted = priorityPieces;
    if (peerBitfield == null || wanted.isEmpty()) {
      return candidates;
    }
    for (int i = wanted.nextSetBit(0); i >= 0 && i < pieceCount; i = wanted.nextSetBit(i + 1)) {
      if (peerBitfield.get(i) && wanted(i) && getPieceState(i) != PieceState.COMPLETE) {
        candidates.add(i);
      }
    }
    return candidates;
  }

  public PieceState getPieceState(int pieceIndex) {
    lock.readLock().lock();
    try {
      return pieceStates[pieceIndex];
    } finally {
      lock.readLock().unlock();
    }
  }

  public void setPieceState(int pieceIndex, PieceState state) {
    java.util.concurrent.CompletableFuture<Void> waiting = null;
    lock.writeLock().lock();
    try {
      PieceState before = pieceStates[pieceIndex];
      pieceStates[pieceIndex] = state;
      if (before == PieceState.COMPLETE) {
        completedCount--;
      } else if (before == PieceState.DOWNLOADING) {
        downloadingCount--;
      }
      if (state == PieceState.COMPLETE) {
        completedCount++;
        incomplete.clear(pieceIndex);
      } else {
        incomplete.set(pieceIndex);
        if (state == PieceState.DOWNLOADING) {
          downloadingCount++;
        }
      }
      if (state == PieceState.COMPLETE) {
        // Mark all blocks as received
        pieceBlockMaps[pieceIndex].set(0, getBlockCount(pieceIndex));
        waiting = completionFutures.remove(pieceIndex);
      } else if (state == PieceState.MISSING) {
        // Clear all blocks
        pieceBlockMaps[pieceIndex].clear();
      }
    } finally {
      lock.writeLock().unlock();
    }
    if (waiting != null) {
      waiting.complete(null);
    }
  }

  /** Marks block as received; returns true if piece is now complete. */
  public boolean markBlockReceived(int pieceIndex, int blockOffset) {
    lock.writeLock().lock();
    try {
      int blockIndex = blockOffset / BLOCK_SIZE;
      pieceBlockMaps[pieceIndex].set(blockIndex);

      if (pieceStates[pieceIndex] == PieceState.MISSING) {
        setPieceState(pieceIndex, PieceState.DOWNLOADING);
      }

      // Check if all blocks received
      int totalBlocks = getBlockCount(pieceIndex);
      return pieceBlockMaps[pieceIndex].cardinality() == totalBlocks;
    } finally {
      lock.writeLock().unlock();
    }
  }

  public boolean hasBlock(int pieceIndex, int blockOffset) {
    lock.readLock().lock();
    try {
      int blockIndex = blockOffset / BLOCK_SIZE;
      return pieceBlockMaps[pieceIndex].get(blockIndex);
    } finally {
      lock.readLock().unlock();
    }
  }

  /** Returns next missing block for piece, or null if complete. */
  public BlockInfo getNextBlock(int pieceIndex) {
    lock.readLock().lock();
    try {
      BitSet blockMap = pieceBlockMaps[pieceIndex];
      int totalBlocks = getBlockCount(pieceIndex);

      for (int i = 0; i < totalBlocks; i++) {
        if (!blockMap.get(i)) {
          int offset = i * BLOCK_SIZE;
          int length = BLOCK_SIZE;

          // Last block may be smaller
          if (i == totalBlocks - 1) {
            int pieceLen = getPieceLength(pieceIndex);
            int remaining = pieceLen - offset;
            if (remaining < BLOCK_SIZE) {
              length = remaining;
            }
          }

          return new BlockInfo(pieceIndex, offset, length);
        }
      }

      return null; // All blocks received
    } finally {
      lock.readLock().unlock();
    }
  }

  public List<BlockInfo> getMissingBlocks(int pieceIndex) {
    lock.readLock().lock();
    try {
      List<BlockInfo> missing = new ArrayList<>();
      BitSet blockMap = pieceBlockMaps[pieceIndex];
      int totalBlocks = getBlockCount(pieceIndex);

      for (int i = 0; i < totalBlocks; i++) {
        if (!blockMap.get(i)) {
          int offset = i * BLOCK_SIZE;
          int length = BLOCK_SIZE;

          if (i == totalBlocks - 1) {
            int pieceLen = getPieceLength(pieceIndex);
            int remaining = pieceLen - offset;
            if (remaining < BLOCK_SIZE) {
              length = remaining;
            }
          }

          missing.add(new BlockInfo(pieceIndex, offset, length));
        }
      }

      return missing;
    } finally {
      lock.readLock().unlock();
    }
  }

  /** Decides whether a block is left out of {@link #nextMissingBlock}. */
  @FunctionalInterface
  public interface BlockFilter {
    boolean skip(int pieceIndex, int offset);
  }

  /**
   * The first missing block of a piece that the filter does not skip, found without building a list.
   *
   * @param pieceIndex piece
   * @param skip blocks to pass over (for example those already requested)
   * @return the block, or null if every missing block is skipped or none is missing
   */
  public BlockInfo nextMissingBlock(int pieceIndex, BlockFilter skip) {
    lock.readLock().lock();
    try {
      BitSet blockMap = pieceBlockMaps[pieceIndex];
      int totalBlocks = getBlockCount(pieceIndex);
      for (int i = blockMap.nextClearBit(0); i < totalBlocks; i = blockMap.nextClearBit(i + 1)) {
        int offset = i * BLOCK_SIZE;
        if (skip.skip(pieceIndex, offset)) {
          continue;
        }
        int length = BLOCK_SIZE;
        if (i == totalBlocks - 1) {
          length = Math.min(BLOCK_SIZE, getPieceLength(pieceIndex) - offset);
        }
        return new BlockInfo(pieceIndex, offset, length);
      }
      return null;
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Whether a peer has any piece that is not complete yet.
   *
   * @param peerBitfield the pieces the peer has
   * @return true if at least one of them is still needed
   */
  public boolean needsAnyOf(BitSet peerBitfield) {
    lock.readLock().lock();
    try {
      return peerBitfield != null && incomplete.intersects(peerBitfield);
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * The next piece that is not complete, from a given index on.
   *
   * @param from first index to look at
   * @return the piece, or -1 if every piece from there on is complete
   */
  public int nextIncompletePiece(int from) {
    lock.readLock().lock();
    try {
      int next = incomplete.nextSetBit(from);
      return next >= 0 && next < pieceCount ? next : -1;
    } finally {
      lock.readLock().unlock();
    }
  }

  /** Updates peer bitfield for rarest-first calculation. */
  public void updatePeerBitfield(String peerId, BitSet bitfield) {
    lock.writeLock().lock();
    try {
      // Remove old availability if peer was known
      BitSet old = peerBitfields.get(peerId);
      if (old != null) {
        for (int i = 0; i < pieceCount; i++) {
          if (old.get(i)) {
            pieceAvailability[i]--;
          }
        }
      }

      // Add new availability
      peerBitfields.put(peerId, (BitSet) bitfield.clone());
      for (int i = 0; i < pieceCount; i++) {
        if (bitfield.get(i)) {
          pieceAvailability[i]++;
        }
      }
    } finally {
      lock.writeLock().unlock();
    }
  }

  public void removePeer(String peerId) {
    lock.writeLock().lock();
    try {
      BitSet bitfield = peerBitfields.remove(peerId);
      if (bitfield != null) {
        for (int i = 0; i < pieceCount; i++) {
          if (bitfield.get(i)) {
            pieceAvailability[i]--;
          }
        }
      }
    } finally {
      lock.writeLock().unlock();
    }
  }

  /** Selects piece using the given strategy; returns -1 if none suitable. */
  public int selectPiece(BitSet peerBitfield, PieceSelectionStrategy strategy) {
    return selectPiece(peerBitfield, strategy, null);
  }

  /**
   * Select a piece to start or go on with.
   *
   * @param peerBitfield the pieces the peer has
   * @param strategy how to choose among them
   * @param exclude pieces not to choose (the ones already being downloaded, whose blocks are all asked for), or null
   * @return the piece, or -1 if there is none suitable
   */
  public int selectPiece(BitSet peerBitfield, PieceSelectionStrategy strategy, BitSet exclude) {
    if (peerBitfield == null) {
      return -1;
    }
    BitSet candidates = candidates(peerBitfield, exclude);
    if (candidates.isEmpty()) {
      return -1;
    }
    switch (strategy) {
      case RANDOM_FIRST:
        return selectRandomPiece(candidates);
      case SEQUENTIAL:
      case ENDGAME:
        return candidates.nextSetBit(0);
      case RAREST_FIRST:
      default:
        return rarestOf(candidates);
    }
  }

  /**
   * Determine the best strategy based on download progress.
   *
   * @return recommended strategy
   */
  public PieceSelectionStrategy getRecommendedStrategy() {
    lock.readLock().lock();
    try {
      int completed = getCompletedCount();
      int missing = pieceCount - completed - getDownloadingCount();

      // Random-first until we have at least one complete piece
      if (completed == 0) {
        return PieceSelectionStrategy.RANDOM_FIRST;
      }

      // Endgame when very few pieces remain
      if (missing <= ENDGAME_THRESHOLD) {
        return PieceSelectionStrategy.ENDGAME;
      }

      // Default to rarest-first
      return PieceSelectionStrategy.RAREST_FIRST;
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Pick a piece at random (for the start, when a first piece should complete soon whichever it is): from a random place
   * in the candidates on, the first one nobody has made progress on, or else the first candidate.
   */
  private int selectRandomPiece(BitSet candidates) {
    lock.readLock().lock();
    try {
      int start = random.nextInt(pieceCount);
      for (int pass = 0; pass < 2; pass++) {
        int from = pass == 0 ? start : 0;
        int to = pass == 0 ? pieceCount : start;
        for (int i = candidates.nextSetBit(from); i >= 0 && i < to; i = candidates.nextSetBit(i + 1)) {
          if (pieceStates[i] == PieceState.MISSING || pieceBlockMaps[i].isEmpty()) {
            return i;
          }
        }
      }
      return candidates.nextSetBit(0);
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Select the rarest piece that the peer has and we need.
   *
   * @param peerBitfield the peer's bitfield
   * @return piece index or -1 if no suitable piece
   */
  public int selectRarestPiece(BitSet peerBitfield) {
    lock.readLock().lock();
    try {
      BitSet candidates = (BitSet) peerBitfield.clone();
      candidates.and(incomplete);
      return rarestOf(candidates);
    } finally {
      lock.readLock().unlock();
    }
  }

  private static final int RAREST_WINDOW = 2048;

  /** The candidate that the fewest peers have (the lowest index among equals), or -1. */
  private int rarestOf(BitSet candidates) {
    lock.readLock().lock();
    try {
      int rarestPiece = -1;
      int lowestAvailability = Integer.MAX_VALUE;
      int looked = 0;
      for (int i = candidates.nextSetBit(0); i >= 0 && i < pieceCount; i = candidates.nextSetBit(i + 1)) {
        int availability = pieceAvailability[i];
        if (availability < lowestAvailability) {
          lowestAvailability = availability;
          rarestPiece = i;
          if (availability <= 1) {
            break; // nothing is rarer than a piece one peer has
          }
        }
        // A choice is made for every request; going through tens of thousands of pieces each time was the biggest
        // use of CPU in a download. The rarest among the next few thousand is as good for the swarm.
        if (++looked >= RAREST_WINDOW) {
          break;
        }
      }
      return rarestPiece;
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Get the availability count for a piece.
   *
   * @param pieceIndex the piece index
   * @return number of peers that have this piece
   */
  public int getPieceAvailability(int pieceIndex) {
    lock.readLock().lock();
    try {
      return pieceAvailability[pieceIndex];
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Get count of completed pieces.
   *
   * @return number of complete pieces
   */
  public int getCompletedCount() {
    lock.readLock().lock();
    try {
      return completedCount;
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Get count of pieces in progress.
   *
   * @return number of downloading pieces
   */
  public int getDownloadingCount() {
    lock.readLock().lock();
    try {
      return downloadingCount;
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Check if download is complete.
   *
   * @return true if all pieces complete
   */
  public boolean isComplete() {
    int[] levels = pieceLevels;
    if (levels == null) {
      return getCompletedCount() == pieceCount;
    }
    lock.readLock().lock();
    try {
      for (int i = 0; i < pieceCount; i++) {
        if (levels[i] > 0 && pieceStates[i] != PieceState.COMPLETE) {
          return false;
        }
      }
      return true;
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Get total piece count.
   *
   * @return piece count
   */
  public int getPieceCount() {
    return pieceCount;
  }

  /**
   * Get standard piece length.
   *
   * @return piece length
   */
  public int getStandardPieceLength() {
    return pieceLength;
  }

  /**
   * Get total length.
   *
   * @return total length
   */
  public long getTotalLength() {
    return totalLength;
  }

  /**
   * Get bitfield representing complete pieces.
   *
   * @return bitset of complete pieces
   */
  public BitSet getCompleteBitfield() {
    lock.readLock().lock();
    try {
      BitSet result = new BitSet(pieceCount);
      for (int i = 0; i < pieceCount; i++) {
        if (pieceStates[i] == PieceState.COMPLETE) {
          result.set(i);
        }
      }
      return result;
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Reset a piece to missing state (e.g., after verification failure).
   *
   * @param pieceIndex the piece index
   */
  public void resetPiece(int pieceIndex) {
    setPieceState(pieceIndex, PieceState.MISSING);
  }
}
