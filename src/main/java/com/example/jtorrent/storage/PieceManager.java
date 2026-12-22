package com.example.jtorrent.storage;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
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
  private volatile long playbackUntil;
  private volatile BitSet priorityPieces = new BitSet();
  // Published immutable mask for lock-free isWanted queries. Null means all pieces.
  private volatile BitSet wantedPieces;
  /** The pieces of each wanted level, highest level first, so that the level to choose from is found without a scan. */
  private BitSet[] levelSets = new BitSet[0];
  /** Pieces that are not complete: kept up to date by {@link #setPieceState}. */
  private final BitSet incomplete;
  // Aliases incomplete until file priorities are enabled. Both are protected by lock.
  private BitSet wantedIncomplete;
  // Retain at most one mask per torrent. Concurrent selectors borrow distinct masks.
  private final AtomicReference<BitSet> spareCandidates = new AtomicReference<>();
  private int completedCount;
  private int downloadingCount;

  private final int pieceCount;
  private final int pieceLength;
  private final long totalLength;
  private final PieceState[] pieceStates;
  // A null slot is implicit: all blocks for COMPLETE, none for a fresh or reset piece.
  private static final BitSet EMPTY_BLOCKS = new BitSet(0);
  private final BitSet[] pieceBlockMaps;
  // A complete seed contributes equally to every piece. Keep one offset and never mutate the marker.
  private static final BitSet COMPLETE_SEED = new BitSet(0);
  private int completeSeeds;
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
    this.wantedIncomplete = incomplete;

    java.util.Arrays.fill(pieceStates, PieceState.MISSING);
  }

  public int getBlockCount(int pieceIndex) {
    int length = getPieceLength(pieceIndex);
    return (int) ((length + (long) BLOCK_SIZE - 1) / BLOCK_SIZE);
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
    playbackUntil = 0;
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
        int priority = levels[i];
        if (priority > 0) {
          byLevel.computeIfAbsent(priority, level -> new BitSet(pieceCount)).set(i);
        }
      }
    }
    BitSet[] masks = byLevel.values().toArray(new BitSet[0]);
    BitSet wanted = null;
    if (levels != null) {
      wanted = new BitSet(pieceCount);
      for (BitSet mask : masks) {
        wanted.or(mask);
      }
      if (wanted.cardinality() == pieceCount) {
        wanted = null;
      }
    }
    lock.writeLock().lock();
    try {
      if (wanted == null) {
        wantedIncomplete = incomplete;
      } else {
        wantedIncomplete = (BitSet) wanted.clone();
        wantedIncomplete.and(incomplete);
      }
      levelSets = masks.length > 1 ? masks : new BitSet[0];
      wantedPieces = wanted;
    } finally {
      lock.writeLock().unlock();
    }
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
    BitSet mask = wantedPieces;
    return mask == null || mask.get(piece);
  }

  /** Whether a connected peer has the piece. */
  public boolean offered(int pieceIndex) {
    lock.readLock().lock();
    try {
      return completeSeeds > 0 || pieceAvailability[pieceIndex] > 0;
    } finally {
      lock.readLock().unlock();
    }
  }

  /** Under the read lock, choose the highest available level before applying in-flight exclusions. */
  private void candidates(BitSet base, BitSet peerBitfield, BitSet exclude) {
    base.clear();
    base.or(wantedIncomplete);
    base.and(peerBitfield);
    if (levelSets.length > 1) {
      for (BitSet level : levelSets) {
        if (level.intersects(base)) {
          base.and(level);
          break;
        }
      }
    }
    if (exclude != null) {
      base.andNot(exclude);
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
    BitSet wanted = priorityPieces;
    if (peerBitfield == null || wanted.isEmpty()) {
      return List.of();
    }
    List<Integer> candidates = new ArrayList<>();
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
      if (wantedPieces != null && wantedPieces.get(pieceIndex)) {
        wantedIncomplete.set(pieceIndex, state != PieceState.COMPLETE);
      }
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
        pieceBlockMaps[pieceIndex] = null;
        waiting = completionFutures.remove(pieceIndex);
      } else if (state == PieceState.MISSING) {
        pieceBlockMaps[pieceIndex] = null;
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
      if (blockOffset < 0 || blockOffset >= getPieceLength(pieceIndex) || blockOffset % BLOCK_SIZE != 0
          || pieceStates[pieceIndex] == PieceState.COMPLETE) {
        return false;
      }
      int blockIndex = blockOffset / BLOCK_SIZE;
      BitSet blocks = pieceBlockMaps[pieceIndex];
      if (blocks == null) {
        blocks = new BitSet(getBlockCount(pieceIndex));
        pieceBlockMaps[pieceIndex] = blocks;
      } else if (blocks.get(blockIndex)) {
        return false;
      }
      blocks.set(blockIndex);

      if (pieceStates[pieceIndex] == PieceState.MISSING) {
        setPieceState(pieceIndex, PieceState.DOWNLOADING);
      }

      // Check if all blocks received
      int totalBlocks = getBlockCount(pieceIndex);
      return blocks.cardinality() == totalBlocks;
    } finally {
      lock.writeLock().unlock();
    }
  }

  public boolean hasBlock(int pieceIndex, int blockOffset) {
    lock.readLock().lock();
    try {
      int blockIndex = blockOffset / BLOCK_SIZE;
      return blockOffset >= 0 && blockOffset < getPieceLength(pieceIndex)
          && (pieceStates[pieceIndex] == PieceState.COMPLETE
              || (pieceBlockMaps[pieceIndex] != null && pieceBlockMaps[pieceIndex].get(blockIndex)));
    } finally {
      lock.readLock().unlock();
    }
  }

  public List<BlockInfo> getMissingBlocks(int pieceIndex) {
    lock.readLock().lock();
    try {
      List<BlockInfo> missing = new ArrayList<>();
      if (pieceStates[pieceIndex] == PieceState.COMPLETE) {
        return missing;
      }
      BitSet blockMap = pieceBlockMaps[pieceIndex] == null ? EMPTY_BLOCKS : pieceBlockMaps[pieceIndex];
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

  /** During playback, reserve capacity for the current window. Expire it if reads stall. */
  public void setPlaybackWindow(BitSet pieces) {
    priorityPieces = (BitSet) pieces.clone();
    playbackUntil = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
  }

  /** A stalled or stopped reader must never freeze unrelated downloads indefinitely. */
  public boolean fillingPlaybackWindow() {
    long until = playbackUntil;
    if (until == 0 || System.nanoTime() - until >= 0) {
      return false;
    }
    lock.readLock().lock();
    try {
      return wantedIncomplete.intersects(priorityPieces);
    } finally {
      lock.readLock().unlock();
    }
  }

  /** Find a stream block in priority order without allocating a list for each request. */
  public BlockInfo nextPriorityBlock(BitSet peer, BlockFilter skip) {
    BitSet priority = priorityPieces;
    if (peer == null || priority.isEmpty()) {
      return null;
    }
    for (int i = priority.nextSetBit(0); i >= 0 && i < pieceCount; i = priority.nextSetBit(i + 1)) {
      if (peer.get(i) && wanted(i)) {
        BlockInfo block = nextMissingBlock(i, skip);
        if (block != null) {
          return block;
        }
      }
    }
    return null;
  }

  /**
   * The first missing block of a piece that the filter does not skip, found without building a list.
   *
   * @param pieceIndex piece
   * @param skip blocks to pass over (for example those already requested)
   * @return the block, or null if every missing block is skipped or none is missing
   */
  public BlockInfo nextMissingBlock(int pieceIndex, BlockFilter skip) {
    return nextMissingBlock(pieceIndex, 0, skip);
  }

  /** Search from a block hint and wrap once, so a gap before the hint can never strand a piece. */
  public BlockInfo nextMissingBlock(int pieceIndex, int startBlock, BlockFilter skip) {
    lock.readLock().lock();
    try {
      if (pieceStates[pieceIndex] == PieceState.COMPLETE) {
        return null;
      }
      BitSet blockMap = pieceBlockMaps[pieceIndex] == null ? EMPTY_BLOCKS : pieceBlockMaps[pieceIndex];
      int totalBlocks = getBlockCount(pieceIndex);
      for (int pass = 0; pass < (startBlock > 0 ? 2 : 1); pass++) {
        int from = pass == 0 ? startBlock : 0;
        int end = pass == 0 ? totalBlocks : Math.min(startBlock, totalBlocks);
        for (int i = blockMap.nextClearBit(from); i < end; i = blockMap.nextClearBit(i + 1)) {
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
      }
      return null;
    } finally {
      lock.readLock().unlock();
    }
  }

  /**
   * Whether a peer has any wanted piece that is not complete yet.
   *
   * @param peerBitfield the pieces the peer has
   * @return true if at least one of them is still needed
   */
  public boolean needsAnyOf(BitSet peerBitfield) {
    lock.readLock().lock();
    try {
      return peerBitfield != null && wantedIncomplete.intersects(peerBitfield);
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
    return nextIncompletePiece(from, false);
  }

  /** First incomplete piece at or after from, optionally ignoring skipped files. */
  public int nextIncompletePiece(int from, boolean wantedOnly) {
    lock.readLock().lock();
    try {
      int next = (wantedOnly ? wantedIncomplete : incomplete).nextSetBit(from);
      return next >= 0 && next < pieceCount ? next : -1;
    } finally {
      lock.readLock().unlock();
    }
  }

  /** Updates peer bitfield for rarest-first calculation. */
  public void updatePeerBitfield(String peerId, BitSet bitfield) {
    lock.writeLock().lock();
    try {
      BitSet snapshot = bitfield.nextClearBit(0) >= pieceCount ? COMPLETE_SEED : (BitSet) bitfield.clone();
      adjustAvailability(peerBitfields.put(peerId, snapshot), -1);
      adjustAvailability(snapshot, 1);
    } finally {
      lock.writeLock().unlock();
    }
  }

  private void adjustAvailability(BitSet pieces, int delta) {
    if (pieces == COMPLETE_SEED) {
      completeSeeds += delta;
    } else if (pieces != null) {
      for (int i = pieces.nextSetBit(0); i >= 0 && i < pieceCount; i = pieces.nextSetBit(i + 1)) {
        pieceAvailability[i] += delta;
      }
    }
  }

  /** A HAVE adds one source at most, and cannot recreate a disconnected peer. */
  public void peerHasPiece(String peerId, int piece) {
    if (piece < 0 || piece >= pieceCount) {
      return;
    }
    lock.writeLock().lock();
    try {
      BitSet known = peerBitfields.get(peerId);
      if (known != null && known != COMPLETE_SEED && !known.get(piece)) {
        known.set(piece);
        pieceAvailability[piece]++;
      }
    } finally {
      lock.writeLock().unlock();
    }
  }

  public void removePeer(String peerId) {
    lock.writeLock().lock();
    try {
      adjustAvailability(peerBitfields.remove(peerId), -1);
    } finally {
      lock.writeLock().unlock();
    }
  }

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
    BitSet choices = spareCandidates.getAndSet(null);
    if (choices == null) {
      choices = new BitSet(pieceCount);
    }
    lock.readLock().lock();
    try {
      candidates(choices, peerBitfield, exclude);
      if (choices.isEmpty()) {
        return -1;
      }
      return switch (strategy) {
        case RANDOM_FIRST -> selectRandomPiece(choices);
        case SEQUENTIAL, ENDGAME -> choices.nextSetBit(0);
        case RAREST_FIRST -> rarestOf(choices);
      };
    } finally {
      lock.readLock().unlock();
      spareCandidates.set(choices);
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
      int completed = completedCount;
      int missing = pieceCount - completed - downloadingCount;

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
    int start = random.nextInt(pieceCount);
    for (int pass = 0; pass < 2; pass++) {
      int from = pass == 0 ? start : 0;
      int to = pass == 0 ? pieceCount : start;
      for (int i = candidates.nextSetBit(from); i >= 0 && i < to; i = candidates.nextSetBit(i + 1)) {
        if (pieceBlockMaps[i] == null || pieceBlockMaps[i].isEmpty()) {
          return i;
        }
      }
    }
    return candidates.nextSetBit(0);
  }

  private static final int RAREST_WINDOW = 2048;

  /** The candidate that the fewest peers have (the lowest index among equals), or -1. */
  private int rarestOf(BitSet candidates) {
    if (completeSeeds == peerBitfields.size()) {
      return candidates.nextSetBit(0);
    }
    int rarestPiece = -1;
    int lowestAvailability = Integer.MAX_VALUE;
    int looked = 0;
    for (int i = candidates.nextSetBit(0); i >= 0 && i < pieceCount; i = candidates.nextSetBit(i + 1)) {
      int availability = pieceAvailability[i];
      if (availability < lowestAvailability) {
        lowestAvailability = availability;
        rarestPiece = i;
        if (availability == 0 || (completeSeeds == 0 && availability == 1)) {
          break; // no partial peer has this piece, or the offering peer is the only source
        }
      }
      // A choice is made for every request; going through tens of thousands of pieces each time was the biggest
      // use of CPU in a download. The rarest among the next few thousand is as good for the swarm.
      if (++looked >= RAREST_WINDOW) {
        break;
      }
    }
    return rarestPiece;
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
    lock.readLock().lock();
    try {
      return wantedIncomplete.isEmpty();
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
      BitSet result = (BitSet) incomplete.clone();
      result.flip(0, pieceCount);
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
