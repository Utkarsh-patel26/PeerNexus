package com.example.jtorrent.share;

/**
 * What the sender can choose when creating a share.
 *
 * @param pieceSize piece size in bytes (a power of two from 16 KiB to 16 MiB), or 0 to pick one from the total size
 */
public record ShareOptions(int pieceSize) {

  /**
   * The options that fit nearly everyone.
   *
   * @return automatic piece size
   */
  public static ShareOptions defaults() {
    return new ShareOptions(0);
  }
}
