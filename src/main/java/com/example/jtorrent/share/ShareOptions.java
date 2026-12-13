package com.example.jtorrent.share;

/**
 * What the sender can choose when creating a share.
 *
 * @param pieceSize piece size in bytes (a power of two from 16 KiB to 16 MiB), or 0 to pick one from the total size
 * @param privateShare true to share an encrypted copy that only the holder of the link's key can read
 */
public record ShareOptions(int pieceSize, boolean privateShare) {

  /**
   * Options with a piece size and no encryption.
   *
   * @param pieceSize piece size in bytes, or 0 for automatic
   */
  public ShareOptions(int pieceSize) {
    this(pieceSize, false);
  }

  /**
   * The options that fit nearly everyone.
   *
   * @return automatic piece size
   */
  public static ShareOptions defaults() {
    return new ShareOptions(0, false);
  }

  /**
   * Options for a private share: encrypted copy, no DHT, no peer exchange, found only through the link.
   *
   * @return automatic piece size, encrypted
   */
  public static ShareOptions encrypted() {
    return new ShareOptions(0, true);
  }
}
