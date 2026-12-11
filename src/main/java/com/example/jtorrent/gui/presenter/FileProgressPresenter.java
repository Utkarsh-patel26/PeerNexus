package com.example.jtorrent.gui.presenter;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** How much of each file is on disk, worked out from the completed pieces (no JavaFX). */
public final class FileProgressPresenter {

  /**
   * One file in the Files tab.
   *
   * @param path path inside the torrent
   * @param size size in bytes
   * @param doneBytes bytes of the file that lie in completed pieces
   * @param progress done fraction, 0..1 (an empty file is complete)
   */
  public record FileProgress(String path, long size, long doneBytes, double progress) {
  }

  private FileProgressPresenter() {
  }

  /**
   * Work out the progress of every file.
   *
   * @param paths the files in torrent order
   * @param sizes their sizes
   * @param pieceLength length of every piece but the last
   * @param completed the pieces that are complete and verified
   * @return one entry per file
   */
  public static List<FileProgress> compute(List<String> paths, List<Long> sizes, int pieceLength, BitSet completed) {
    List<FileProgress> result = new ArrayList<>();
    long fileStart = 0;
    for (int i = 0; i < paths.size(); i++) {
      long size = sizes.get(i);
      long done = 0;
      if (size > 0) {
        long fileEnd = fileStart + size;
        int first = (int) (fileStart / pieceLength);
        int last = (int) ((fileEnd - 1) / pieceLength);
        for (int piece = first; piece <= last; piece++) {
          if (completed.get(piece)) {
            long pieceStart = (long) piece * pieceLength;
            long pieceEnd = pieceStart + pieceLength;
            done += Math.min(fileEnd, pieceEnd) - Math.max(fileStart, pieceStart);
          }
        }
      }
      double progress = size == 0 ? 1.0 : Math.min(1.0, done / (double) size);
      result.add(new FileProgress(paths.get(i), size, done, progress));
      fileStart += size;
    }
    return result;
  }
}
