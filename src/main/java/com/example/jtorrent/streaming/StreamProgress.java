package com.example.jtorrent.streaming;

import com.example.jtorrent.parser.TorrentFile;
import java.util.ArrayList;
import java.util.List;

/** How much of one file of a torrent has been downloaded, for the seek bar and for the "buffering" percentage. */
public final class StreamProgress {

  private final StreamSource source;
  private final StreamingPieceSelector selector;

  /**
   * Create the view of one file.
   *
   * @param source the download
   * @param fileIndex the file's index in the torrent
   */
  public StreamProgress(StreamSource source, int fileIndex) {
    this.source = source;
    this.selector = new StreamingPieceSelector(source.torrentFile(), fileIndex, 0);
  }

  /**
   * The parts of the file that are on disk, as fractions of its length: {@code [0.0, 0.25]} means the first quarter.
   * Pieces that touch each other come back as one range.
   *
   * @return the ranges, in order
   */
  public List<double[]> downloadedFractions() {
    TorrentFile torrent = source.torrentFile();
    long length = selector.fileLength();
    List<double[]> ranges = new ArrayList<>();
    if (length <= 0) {
      return ranges;
    }
    long pieceLength = torrent.pieceLength();
    double start = -1;
    double end = -1;
    for (int piece = selector.firstPiece(); piece <= selector.lastPiece(); piece++) {
      if (!source.hasPiece(piece)) {
        if (start >= 0) {
          ranges.add(new double[] {start, end});
          start = -1;
        }
        continue;
      }
      long from = Math.max(piece * pieceLength - selector.fileStart(), 0);
      long to = Math.min((piece + 1) * pieceLength - selector.fileStart(), length);
      if (start < 0) {
        start = (double) from / length;
      }
      end = (double) to / length;
    }
    if (start >= 0) {
      ranges.add(new double[] {start, end});
    }
    return ranges;
  }

  /**
   * How much of what playback needs next is there: the piece at a position and the pieces after it.
   *
   * @param positionInFile where playback is, in bytes
   * @param windowPieces how many pieces from there count as needed
   * @return 0 to 100
   */
  public int percentReady(long positionInFile, int windowPieces) {
    long length = selector.fileLength();
    if (length <= 0 || windowPieces <= 0) {
      return 100;
    }
    int first = selector.pieceAt(Math.min(Math.max(positionInFile, 0), length - 1));
    int last = Math.min(selector.lastPiece(), first + windowPieces - 1);
    int have = 0;
    for (int piece = first; piece <= last; piece++) {
      if (source.hasPiece(piece)) {
        have++;
      }
    }
    return have * 100 / (last - first + 1);
  }

  /**
   * What keeps the first missing piece from coming.
   *
   * @param offset where playback is, in bytes
   * @param window how many pieces from there count as needed
   * @return {@code "peers"}, {@code "pieces"}, or null when nothing is missing or it can be asked for
   */
  public String waitingFor(long offset, int window) {
    if (offset < 0 || offset >= selector.fileLength()) {
      return null;
    }
    int first = selector.pieceAt(offset);
    for (int piece = first; piece <= selector.lastPiece() && piece < first + window; piece++) {
      if (!source.hasPiece(piece)) {
        return source.waitingForPeers() ? "peers" : source.offered(piece) ? null : "pieces";
      }
    }
    return null;
  }

  /** Estimated seconds for the unverified pieces in the current buffer, zero when unavailable. */
  public long bufferSeconds(long offset, int window, long rate) {
    if (rate <= 0 || offset < 0 || offset >= selector.fileLength() || window <= 0) {
      return 0;
    }
    long pieceLength = source.torrentFile().pieceLength();
    long missing = 0;
    int first = selector.pieceAt(offset);
    int end = (int) Math.min((long) selector.lastPiece() + 1, (long) first + window);
    for (int piece = first; piece < end; piece++) {
      if (!source.hasPiece(piece)) {
        missing += Math.min(pieceLength, source.torrentFile().totalLength() - piece * pieceLength);
      }
    }
    return missing == 0 ? 0 : 1 + (missing - 1) / rate;
  }

  /**
   * The share of the file that is on disk.
   *
   * @return 0.0 to 1.0
   */
  public double fractionComplete() {
    double total = 0;
    for (double[] range : downloadedFractions()) {
      total += range[1] - range[0];
    }
    return Math.min(1.0, total);
  }
}
