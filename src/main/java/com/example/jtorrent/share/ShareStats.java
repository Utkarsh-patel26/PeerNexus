package com.example.jtorrent.share;

import java.util.BitSet;
import java.util.List;

/** What the peers connected to a share hold of it, as numbers a person can act on. */
public final class ShareStats {

  private ShareStats() {
  }

  static int percent(BitSet held, int pieceCount) {
    if (held == null || pieceCount <= 0) {
      return 0;
    }
    int count = held.length() <= pieceCount ? held.cardinality() : held.get(0, pieceCount).cardinality();
    return (int) (100L * count / pieceCount);
  }

  /**
   * How many of the peers hold every piece.
   *
   * @param bitfields what each peer says it has; null for a peer that has not said
   * @param pieceCount the number of pieces in the share
   * @return the number of complete copies held elsewhere
   */
  public static int copies(List<BitSet> bitfields, int pieceCount) {
    int copies = 0;
    for (BitSet bitfield : bitfields) {
      if (pieceCount > 0 && bitfield != null && bitfield.nextClearBit(0) >= pieceCount) {
        copies++;
      }
    }
    return copies;
  }

  /**
   * The fewest peers that hold any one piece: 0 means some piece exists nowhere but here.
   *
   * @param bitfields what each peer says it has; null for a peer that has not said
   * @param pieceCount the number of pieces in the share
   * @return the lowest number of copies of a piece among the peers
   */
  public static int availability(List<BitSet> bitfields, int pieceCount) {
    if (pieceCount <= 0 || bitfields.isEmpty()) {
      return 0;
    }
    int lowest = Integer.MAX_VALUE;
    for (int piece = 0; piece < pieceCount; piece++) {
      int holders = 0;
      for (BitSet bitfield : bitfields) {
        if (bitfield != null && bitfield.get(piece)) {
          holders++;
        }
      }
      if (holders == 0) {
        return 0;
      }
      lowest = Math.min(lowest, holders);
    }
    return lowest == Integer.MAX_VALUE ? 0 : lowest;
  }

  /**
   * Whether the sender could go offline without the recipients losing the share: a whole copy exists elsewhere.
   *
   * @param bitfields what each peer says it has
   * @param pieceCount the number of pieces in the share
   * @return true when at least one peer holds everything
   */
  public static boolean safeToGoOffline(List<BitSet> bitfields, int pieceCount) {
    return copies(bitfields, pieceCount) >= 1;
  }
}
