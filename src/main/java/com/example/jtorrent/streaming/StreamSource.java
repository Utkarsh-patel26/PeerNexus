package com.example.jtorrent.streaming;

import com.example.jtorrent.parser.TorrentFile;
import java.io.IOException;
import java.util.BitSet;
import java.util.concurrent.CompletableFuture;

/** What streaming needs from a running download: the metadata, completed pieces, their bytes and a way to ask for pieces first. */
public interface StreamSource {

  /**
   * The torrent being downloaded.
   *
   * @return metadata, or null while it is still being fetched
   */
  TorrentFile torrentFile();

  /** An active download is waiting for peer discovery after losing all connections. */
  default boolean waitingForPeers() {
    return false;
  }

  /** Whether somebody who is connected has the piece. */
  default boolean offered(int pieceIndex) {
    return true;
  }

  /**
   * A future that completes when the piece is downloaded and verified (already completed if it is).
   *
   * @param pieceIndex piece
   * @return future
   */
  CompletableFuture<Void> whenPieceComplete(int pieceIndex);

  /**
   * Read bytes of a completed piece from disk.
   *
   * @param pieceIndex piece
   * @param offset offset within the piece
   * @param length number of bytes
   * @return the bytes
   * @throws IOException if the read fails
   */
  byte[] readBlock(int pieceIndex, int offset, int length) throws IOException;

  /**
   * Whether a piece is downloaded and verified.
   *
   * @param pieceIndex piece
   * @return true when it is on disk
   */
  default boolean hasPiece(int pieceIndex) {
    return whenPieceComplete(pieceIndex).isDone();
  }

  /**
   * Ask the downloader to fetch these pieces before any others (lowest index first); empty clears the request.
   *
   * @param pieces pieces needed now
   */
  void prioritize(BitSet pieces);

  /** A player needs a contiguous buffer before ordinary background traffic resumes. */
  default void playbackWindow(BitSet pieces) {
    prioritize(pieces);
  }
}
