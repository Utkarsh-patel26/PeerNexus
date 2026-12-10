package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.storage.FilePriority;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;

/** What the torrent properties dialog shows, worked out without JavaFX. */
public final class PropertiesPresenter {

  /** One file of the torrent. */
  public record FileRow(int index, String path, long size, FilePriority priority) {
  }

  /** Everything the properties dialog shows. {@code created} is null when the torrent has no creation date. */
  public record Properties(String name, String infoHash, long totalSize, int pieceCount, int pieceLength,
      String savePath, List<FileRow> files, List<String> trackers, String createdBy, String comment,
      Instant created, boolean isPrivate, double ratio) {
  }

  private PropertiesPresenter() {
  }

  /**
   * Describe a running or stopped session's torrent.
   *
   * @param session the session
   * @return the properties
   * @throws IllegalStateException if a magnet link's metadata has not arrived yet
   */
  public static Properties describe(TorrentSession session) {
    TorrentFile torrent = session.getTorrentFile();
    if (torrent == null) {
      throw new IllegalStateException("The torrent's details are not known yet; the metadata is still being fetched");
    }
    long downloaded = session.getDownloadState() == null ? 0 : session.getDownloadState().getDownloadedBytes();
    return describe(torrent, session.getOutputDirectory(), session.getTotalUploadedBytes(), downloaded,
        session::getFilePriority);
  }

  /**
   * Describe a torrent.
   *
   * @param torrent parsed torrent
   * @param savePath where it is saved
   * @param uploaded bytes uploaded so far
   * @param downloaded bytes downloaded so far
   * @param priorities priority of each file by index
   * @return the properties
   */
  public static Properties describe(TorrentFile torrent, Path savePath, long uploaded, long downloaded,
      IntFunction<FilePriority> priorities) {
    List<FileRow> files = new ArrayList<>();
    if (torrent.isSingleFile()) {
      files.add(new FileRow(0, torrent.name(), torrent.totalLength(), priorities.apply(0)));
    } else {
      int index = 0;
      for (FileEntry entry : torrent.files()) {
        files.add(new FileRow(index, entry.path(), entry.length(), priorities.apply(index)));
        index++;
      }
    }
    Set<String> trackers = new LinkedHashSet<>();
    if (torrent.primaryAnnounce() != null) {
      trackers.add(torrent.primaryAnnounce().toString());
    }
    for (URI tracker : torrent.announceList()) {
      trackers.add(tracker.toString());
    }
    Map<String, Object> root = torrent.rootDict();
    Instant created = root.get("creation date") instanceof Number seconds
        ? Instant.ofEpochSecond(seconds.longValue()) : null;
    return new Properties(torrent.name(), torrent.infoHashHex(), torrent.totalLength(), torrent.pieceCount(),
        torrent.pieceLength(), savePath.toString(), List.copyOf(files), List.copyOf(trackers),
        text(root.get("created by")), text(root.get("comment")), created, torrent.isPrivate(),
        downloaded <= 0 ? 0 : (double) uploaded / downloaded);
  }

  private static String text(Object value) {
    if (value instanceof byte[] bytes) {
      return new String(bytes, StandardCharsets.UTF_8);
    }
    return value == null ? "" : value.toString();
  }

  /**
   * The name of a priority as the user sees it.
   *
   * @param priority priority
   * @return label
   */
  public static String label(FilePriority priority) {
    return switch (priority) {
      case SKIP -> "Skip";
      case LOW -> "Low";
      case NORMAL -> "Normal";
      case HIGH -> "High";
    };
  }
}
