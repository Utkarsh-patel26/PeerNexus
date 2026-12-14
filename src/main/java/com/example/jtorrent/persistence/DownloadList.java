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
  public record Entry(String kind, String input, String outputDir) {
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
          entries.put(hash, new Entry(kind, input, outputDir));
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
    entries.put(hash, entry);
    save(entries);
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
      downloads.put(hash, fields);
    });
    try {
      Files.createDirectories(file.toAbsolutePath().getParent());
      Path temp = Files.createTempFile(file.toAbsolutePath().getParent(), "downloads", ".tmp");
      Files.writeString(temp, Json.writePretty(Map.of("downloads", downloads)), StandardCharsets.UTF_8);
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      throw new UncheckedIOException("Could not save the list of downloads: " + e.getMessage(), e);
    }
  }
}
