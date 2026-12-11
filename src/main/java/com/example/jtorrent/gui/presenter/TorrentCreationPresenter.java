package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.util.FormatUtils;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The logic behind the "create torrent" dialog: checks the form, writes the torrent and reports the info hash. */
public final class TorrentCreationPresenter {

  /**
   * What the creator dialog asks for.
   *
   * @param input file or directory to share
   * @param output where to write the .torrent
   * @param trackersText announce URLs, one per line
   * @param comment comment, may be blank
   * @param createdBy creator, may be blank
   * @param privateTorrent the private flag
   * @param pieceSize "Auto (recommended)" or a size such as "256 KB" or "2 MB"
   */
  public record Form(String input, String output, String trackersText, String comment, String createdBy,
      boolean privateTorrent, String pieceSize) {
  }

  /**
   * The outcome.
   *
   * @param ok whether the torrent was written
   * @param message the error, or the success text
   * @param infoHash the info hash in upper-case hex, empty on failure
   */
  public record Result(boolean ok, String message, String infoHash) {
  }

  /** Receives progress while the torrent is hashed. */
  public interface Progress {
    void update(long current, long total, String status);
  }

  private TorrentCreationPresenter() {
  }

  /**
   * Check the form and write the torrent (blocking; call it from a background thread).
   *
   * @param form what the user entered
   * @param progress progress callback
   * @return the outcome
   */
  public static Result create(Form form, Progress progress) {
    if (form.input() == null || form.input().isBlank()) {
      return failure("Please select an input file or directory");
    }
    if (form.output() == null || form.output().isBlank()) {
      return failure("Please specify an output file path");
    }
    File input = new File(form.input().trim());
    if (!input.exists()) {
      return failure("The input does not exist: " + input);
    }
    int pieceSize = parsePieceSize(form.pieceSize());
    if (pieceSize < 0) {
      return failure("Unknown piece size: " + form.pieceSize());
    }
    List<String> trackers = new ArrayList<>();
    if (form.trackersText() != null) {
      for (String line : form.trackersText().split("\n")) {
        if (!line.isBlank()) {
          trackers.add(line.trim());
        }
      }
    }
    TorrentCreator.Builder builder = new TorrentCreator.Builder();
    builder.addTrackers(trackers);
    if (form.comment() != null && !form.comment().isBlank()) {
      builder.setComment(form.comment().trim());
    }
    if (form.createdBy() != null && !form.createdBy().isBlank()) {
      builder.setCreatedBy(form.createdBy().trim());
    }
    builder.setPrivate(form.privateTorrent());
    builder.setPieceSize(pieceSize);
    Path output = new File(form.output().trim()).toPath();
    try {
      builder.build().createTorrent(input.toPath(), output, progress::update);
      String hash = FormatUtils.bytesToHex(TorrentCreator.calculateInfoHash(output)).toUpperCase();
      return new Result(true, "Torrent created successfully: " + output, hash);
    } catch (IOException e) {
      return failure("Failed to create torrent: " + e.getMessage());
    }
  }

  private static Result failure(String message) {
    return new Result(false, message, "");
  }

  /**
   * Read a piece size label of the dialog.
   *
   * @param label "Auto (recommended)", "16 KB", "4 MB" ...
   * @return bytes, 0 for automatic, -1 if the label is not understood
   */
  public static int parsePieceSize(String label) {
    if (label == null || label.startsWith("Auto")) {
      return 0;
    }
    String[] parts = label.trim().split(" ");
    if (parts.length != 2) {
      return -1;
    }
    try {
      int size = Integer.parseInt(parts[0]);
      return switch (parts[1]) {
        case "KB" -> size * 1024;
        case "MB" -> size * 1024 * 1024;
        default -> -1;
      };
    } catch (NumberFormatException e) {
      return -1;
    }
  }
}
