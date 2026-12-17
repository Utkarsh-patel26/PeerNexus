package com.example.jtorrent.share;

import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds out why a chunk of a private share would not decrypt: a piece that went bad on the recipient's disk after it was
 * checked (it can be downloaded again) or data that was bad when the sender made the torrent (it cannot be repaired from
 * here).
 */
public final class ShareRepair {

  private ShareRepair() {
  }

  /**
   * The torrent pieces that hold a chunk of one stored file.
   *
   * @param torrent the encrypted share's torrent
   * @param storedName the stored file's name (see {@link PrivateShareFiles#storedName})
   * @param fileNumber the file's number in the share
   * @param chunk the chunk that failed
   * @return the piece numbers, or an empty list when the file is not in the torrent
   */
  public static List<Integer> piecesOfChunk(TorrentFile torrent, String storedName, int fileNumber, long chunk) {
    long start = 0;
    for (FileEntry entry : torrent.files()) {
      List<String> parts = entry.pathComponents();
      if (!parts.isEmpty() && parts.get(parts.size() - 1).equals(storedName)) {
        long from = start + chunk * (PrivateCipher.CHUNK + PrivateCipher.TAG);
        long to = Math.min(start + entry.length(), from + PrivateCipher.CHUNK + PrivateCipher.TAG) - 1;
        List<Integer> pieces = new ArrayList<>();
        if (from > to) {
          return pieces;
        }
        for (long piece = from / torrent.pieceLength(); piece <= to / torrent.pieceLength(); piece++) {
          pieces.add((int) piece);
        }
        return pieces;
      }
      start += entry.length();
    }
    return List.of();
  }

  /**
   * Which of these pieces no longer match the torrent's hashes on disk.
   *
   * @param torrent the torrent
   * @param folder the folder the torrent was saved in (the one named like the torrent)
   * @param pieces the pieces to check
   * @return the pieces whose bytes on disk are wrong or missing
   * @throws IOException if a file cannot be read for a reason other than being absent
   */
  public static List<Integer> damagedPieces(TorrentFile torrent, Path folder, List<Integer> pieces)
      throws IOException {
    List<Integer> damaged = new ArrayList<>();
    for (int piece : pieces) {
      if (!matches(torrent, folder, piece)) {
        damaged.add(piece);
      }
    }
    return damaged;
  }

  private static boolean matches(TorrentFile torrent, Path folder, int piece) throws IOException {
    long pieceStart = (long) piece * torrent.pieceLength();
    long pieceEnd = Math.min(torrent.totalLength(), pieceStart + torrent.pieceLength());
    MessageDigest sha1;
    try {
      // SHA-1 piece hashes are what BEP 3 defines; here they find which pieces of a file are damaged.
      // Integrity against accidental corruption only. See SECURITY.md.
      sha1 = MessageDigest.getInstance("SHA-1");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-1 is not available", e);
    }
    long fileStart = 0;
    for (FileEntry entry : torrent.files()) {
      long fileEnd = fileStart + entry.length();
      long from = Math.max(pieceStart, fileStart);
      long to = Math.min(pieceEnd, fileEnd);
      if (from < to) {
        Path file = folder;
        for (String part : entry.pathComponents()) {
          file = file.resolve(part);
        }
        if (!Files.isRegularFile(file)) {
          return false;
        }
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
          if (in.length() < to - fileStart) {
            return false;
          }
          in.seek(from - fileStart);
          byte[] buffer = new byte[(int) (to - from)];
          in.readFully(buffer);
          sha1.update(buffer);
        }
      }
      fileStart = fileEnd;
    }
    return java.security.MessageDigest.isEqual(sha1.digest(), torrent.pieces().get(piece));
  }
}
