package com.example.jtorrent.streaming;

import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import java.util.BitSet;
import java.util.List;

/** Maps positions inside one file of a torrent to pieces, and decides which pieces to download first for playback. */
public class StreamingPieceSelector {

  private final int pieceLength;
  private final int pieceCount;
  private final long fileStart;
  private final long fileLength;
  private final int lookaheadPieces;

  /**
   * Create a selector for one file.
   *
   * @param torrentFile the torrent
   * @param fileIndex index of the file to stream
   * @param lookaheadPieces how many pieces beyond the ones being read to fetch next
   */
  public StreamingPieceSelector(TorrentFile torrentFile, int fileIndex, int lookaheadPieces) {
    List<FileEntry> files = torrentFile.files();
    if (fileIndex < 0 || fileIndex >= files.size()) {
      throw new IllegalArgumentException("No file " + fileIndex + " in torrent");
    }
    long start = 0;
    for (int i = 0; i < fileIndex; i++) {
      start += files.get(i).length();
    }
    this.fileStart = start;
    this.fileLength = files.get(fileIndex).length();
    this.pieceLength = torrentFile.pieceLength();
    this.pieceCount = torrentFile.pieces().size();
    this.lookaheadPieces = lookaheadPieces;
  }

  /**
   * Offset of the file within the torrent's byte stream.
   *
   * @return start offset
   */
  public long fileStart() {
    return fileStart;
  }

  /**
   * Length of the file.
   *
   * @return bytes
   */
  public long fileLength() {
    return fileLength;
  }

  /**
   * Piece containing a position of the file.
   *
   * @param positionInFile byte offset in the file
   * @return piece index
   */
  public int pieceAt(long positionInFile) {
    return (int) ((fileStart + positionInFile) / pieceLength);
  }

  /**
   * First piece holding bytes of the file.
   *
   * @return piece index
   */
  public int firstPiece() {
    return pieceAt(0);
  }

  /**
   * Last piece holding bytes of the file.
   *
   * @return piece index
   */
  public int lastPiece() {
    return pieceAt(Math.max(0, fileLength - 1));
  }

  /**
   * Pieces that hold the bytes {@code [position, position + length)} of the file.
   *
   * @param position start in the file
   * @param length number of bytes
   * @return pieces, as a bit set
   */
  public BitSet piecesFor(long position, long length) {
    BitSet pieces = new BitSet(pieceCount);
    if (length > 0) {
      pieces.set(pieceAt(position), pieceAt(position + length - 1) + 1);
    }
    return pieces;
  }

  /**
   * Pieces to download first for a read: the ones it needs, then the lookahead after them (never past the file).
   *
   * @param position start of the read in the file
   * @param length number of bytes read
   * @return pieces, lowest index first when iterated
   */
  public BitSet priorityFor(long position, long length) {
    BitSet pieces = piecesFor(position, length);
    if (pieces.isEmpty()) {
      return pieces;
    }
    int last = pieces.length() - 1;
    int lookaheadEnd = Math.min(lastPiece(), last + lookaheadPieces);
    if (lookaheadEnd > last) {
      pieces.set(last + 1, lookaheadEnd + 1);
    }
    return pieces;
  }
}
