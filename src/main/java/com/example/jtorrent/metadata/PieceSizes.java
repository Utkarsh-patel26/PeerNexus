package com.example.jtorrent.metadata;

/** The one place that decides how big a piece is for a given total size. */
public final class PieceSizes {

  public static final int MIN = 16 * 1024;
  public static final int MAX = 16 * 1024 * 1024;

  private PieceSizes() {
  }

  /**
   * The piece size for a payload: a power of two from 16 KiB to 16 MiB that gives about 750 to 1500 pieces where the
   * range allows (1 GiB gives 1 MiB, 20 GiB and 100 GiB give 16 MiB).
   *
   * @param totalLength total payload size in bytes
   * @return the piece size in bytes
   * @throws IllegalArgumentException for a negative length
   */
  public static int forTotalLength(long totalLength) {
    if (totalLength < 0) {
      throw new IllegalArgumentException("A size cannot be negative: " + totalLength);
    }
    long target = totalLength / 1500;
    long size = MIN;
    while (size < target && size < MAX) {
      size *= 2;
    }
    return (int) size;
  }
}
