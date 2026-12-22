package com.example.jtorrent.persistence;

import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** The downloads the user has added, kept on disk so they come back after a restart. */
public final class DownloadList {

  /** One download: what it was added from and where it is saved. */
  public record Entry(String kind, String input, String outputDir, boolean paused, boolean chooseFiles,
      boolean privateMagnet) {
    public Entry(String kind, String input, String outputDir, boolean paused, boolean chooseFiles) {
      this(kind, input, outputDir, paused, chooseFiles, false);
    }

    public Entry(String kind, String input, String outputDir) {
      this(kind, input, outputDir, false, false);
    }
  }

  private static final Set<String> KINDS = Set.of("file", "magnet", "link");
  private static final Pattern HASH = Pattern.compile("[0-9a-f]{40}");
  private static final int MAX_FILE_BYTES = 8 * 1024 * 1024;

  private final Path file;

  public DownloadList(Path file) {
    this.file = file;
  }

  /**
   * The saved downloads by info hash. A file that cannot be read is ignored, never an error: the list is a
   * convenience and must not stop the application from starting.
   *
   * @return hash to entry, in the order they were added
   */
  public synchronized Map<String, Entry> load() {
    Map<String, Entry> entries = new LinkedHashMap<>();
    try {
      if (!Files.isRegularFile(file) || Files.size(file) > MAX_FILE_BYTES) {
        return entries;
      }
      Object root = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
      if (!(root instanceof Map<?, ?> top) || !(top.get("downloads") instanceof Map<?, ?> downloads)) {
        return entries;
      }
      for (Map.Entry<?, ?> item : downloads.entrySet()) {
        if (item.getKey() instanceof String hash && HASH.matcher(hash).matches()
            && item.getValue() instanceof Map<?, ?> fields && fields.get("kind") instanceof String kind
            && KINDS.contains(kind) && fields.get("input") instanceof String input
            && fields.get("outputDir") instanceof String outputDir) {
          entries.put(hash, new Entry(kind, input, outputDir, Boolean.TRUE.equals(fields.get("paused")),
              Boolean.TRUE.equals(fields.get("chooseFiles")), Boolean.TRUE.equals(fields.get("privateMagnet"))));
        }
      }
    } catch (IOException | RuntimeException e) {
      return new LinkedHashMap<>();
    }
    return entries;
  }

  /**
   * Remember a download.
   *
   * @param hash info hash (hex)
   * @param entry what it was added from
   */
  public synchronized void put(String hash, Entry entry) {
    Map<String, Entry> entries = load();
    Entry old = entries.get(hash);
    // Restoring a share link registers its source again. Preserve the user's pause choice.
    if (entry.equals(old) || (old != null && old.kind().equals("link") && entry.kind().equals("link")
        && old.input().equals(entry.input()) && old.outputDir().equals(entry.outputDir()))) {
      return;
    }
    entries.put(hash, entry);
    save(entries);
  }

  /** Keep a learned restriction across restarts without recreating an entry the user removed. */
  public synchronized void restrictMagnet(String hash) {
    Map<String, Entry> entries = load();
    Entry entry = entries.get(hash);
    if (entry != null && entry.kind().equals("magnet") && !entry.privateMagnet()) {
      entries.put(hash, new Entry(entry.kind(), entry.input(), entry.outputDir(), entry.paused(), entry.chooseFiles(),
          true));
      save(entries);
    }
  }

  /** Remember an explicit pause or resume in one replacement, even for the entire queue. */
  public synchronized void setPaused(java.util.Collection<String> hashes, boolean paused) {
    Map<String, Entry> entries = load();
    boolean changed = false;
    for (String hash : hashes) {
      Entry entry = entries.get(hash);
      if (entry != null && entry.paused() != paused) {
        entries.put(hash, new Entry(entry.kind(), entry.input(), entry.outputDir(), paused, entry.chooseFiles(),
            entry.privateMagnet()));
        changed = true;
      }
    }
    if (changed) {
      save(entries);
    }
  }

  /**
   * Forget a download.
   *
   * @param hash info hash (hex)
   */
  public synchronized void remove(String hash) {
    Map<String, Entry> entries = load();
    if (entries.remove(hash) != null) {
      save(entries);
    }
  }

  private void save(Map<String, Entry> entries) {
    Map<String, Object> downloads = new LinkedHashMap<>();
    entries.forEach((hash, entry) -> {
      Map<String, Object> fields = new LinkedHashMap<>();
      fields.put("kind", entry.kind());
      fields.put("input", entry.input());
      fields.put("outputDir", entry.outputDir());
      if (entry.paused()) {
        fields.put("paused", true);
      }
      if (entry.privateMagnet()) {
        fields.put("privateMagnet", true);
      }
      if (entry.chooseFiles()) {
        fields.put("chooseFiles", true);
      }
      downloads.put(hash, fields);
    });
    try {
      Files.createDirectories(file.toAbsolutePath().getParent());
      Path temp = Files.createTempFile(file.toAbsolutePath().getParent(), "downloads", ".tmp");
      try {
        Files.writeString(temp, Json.writePretty(Map.of("downloads", downloads)), StandardCharsets.UTF_8);
        if (Files.size(temp) > MAX_FILE_BYTES) {
          throw new IOException("Download list exceeds " + MAX_FILE_BYTES + " bytes");
        }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } finally {
        Files.deleteIfExists(temp);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Could not save the list of downloads: " + e.getMessage(), e);
    }
  }
}
