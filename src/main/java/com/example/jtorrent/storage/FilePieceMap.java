package com.example.jtorrent.storage;

import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import java.util.List;

/** Maps the priority of each file of a torrent onto the pieces that hold its bytes. */
public final class FilePieceMap {

  private FilePieceMap() {
  }

  /**
   * The level of every piece: the highest priority among the files that have bytes in it, so a piece shared by a
   * skipped and a wanted file is still downloaded. A piece that holds no byte of a file that is wanted gets 0.
   *
   * @param torrent the torrent
   * @param priorities one priority per file, in torrent order
   * @return level (0 skip, 1 low, 2 normal, 3 high) per piece
   */
  public static int[] pieceLevels(TorrentFile torrent, FilePriority[] priorities) {
    List<FileEntry> files = torrent.files();
    if (files.size() != priorities.length) {
      throw new IllegalArgumentException("The torrent has " + files.size() + " files but " + priorities.length
          + " priorities were given");
    }
    int[] levels = new int[torrent.pieceCount()];
    long pieceLength = torrent.pieceLength();
    long offset = 0;
    for (int f = 0; f < files.size(); f++) {
      long length = files.get(f).length();
      if (length > 0 && !files.get(f).isPadding()) {
        int first = (int) (offset / pieceLength);
        int last = (int) ((offset + length - 1) / pieceLength);
        for (int piece = first; piece <= last && piece < levels.length; piece++) {
          levels[piece] = Math.max(levels[piece], priorities[f].level());
        }
      }
      offset += length;
    }
    return levels;
  }
}
