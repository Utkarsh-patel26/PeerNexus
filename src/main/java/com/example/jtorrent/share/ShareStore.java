package com.example.jtorrent.share;

import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/** The shares a node has made, kept in the state directory so they are still there after a restart. */
final class ShareStore {

  /** One remembered share. */
  record Entry(String infoHash, String root, String torrent, long bytes, ShareStatus status, ShareTerms terms,
      int finished, String key, String cache) {
  }

  // File locks coordinate processes. The JVM lock prevents overlapping channels in this process.
  private static final ReentrantLock WRITERS = new ReentrantLock();
  private final Path file;
  private boolean backupRequired;

  ShareStore(Path stateDirectory) {
    this.file = stateDirectory.resolve("shares.json");
  }

  synchronized void preserveBeforeSave() {
    backupRequired = true;
  }

  synchronized List<Entry> load() {
    backupRequired = false;
    if (!Files.isRegularFile(file)) {
      return List.of();
    }
    try {
      Object parsed = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
      List<Entry> entries = new ArrayList<>();
      if (parsed instanceof List<?> list) {
        for (Object item : list) {
          if (item instanceof Map<?, ?> map) {
            try {
              entries.add(read(map));
            } catch (IllegalArgumentException | java.time.DateTimeException invalidEntry) {
              // A damaged status, date or copy limit must not hide the other shares.
              backupRequired = true;
            }
          } else {
            backupRequired = true;
          }
        }
      } else {
        backupRequired = true;
      }
      return entries;
    } catch (IOException | RuntimeException e) {
      backupRequired = true;
      return List.of();
    }
  }

  private static Entry read(Map<?, ?> map) {
    if ((map.get("key") != null && !(map.get("key") instanceof String))
        || (map.get("cache") != null && !(map.get("cache") instanceof String))) {
      throw new IllegalArgumentException("Invalid private share fields");
    }
    if (map.get("expiresAt") != null && !(map.get("expiresAt") instanceof String)) {
      throw new IllegalArgumentException("Invalid share deadline");
    }
    String expires = (String) map.get("expiresAt");
    int max = count(map, "maxCopies");
    int finished = count(map, "finished");
    return new Entry(String.valueOf(map.get("infoHash")), String.valueOf(map.get("root")),
        String.valueOf(map.get("torrent")), map.get("bytes") instanceof Number number ? number.longValue() : 0,
        ShareStatus.valueOf(String.valueOf(map.get("status"))),
        new ShareTerms(expires == null ? null : Instant.parse(expires), max), finished,
        map.get("key") instanceof String key ? key : null, map.get("cache") instanceof String cache ? cache : null);
  }

  private static int count(Map<?, ?> map, String field) {
    if (!map.containsKey(field)) {
      return 0;
    }
    if (map.get(field) instanceof Long number && number >= 0 && number <= Integer.MAX_VALUE) {
      return number.intValue();
    }
    throw new IllegalArgumentException("Invalid share count");
  }

  private static Path privateFile(Path directory, String suffix) throws IOException {
    return directory.getFileSystem().supportedFileAttributeViews().contains("posix")
        ? Files.createTempFile(directory, ".shares-", suffix,
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        : Files.createTempFile(directory, ".shares-", suffix);
  }

  private static Map<String, Entry> index(List<Entry> entries) {
    Map<String, Entry> result = new LinkedHashMap<>();
    for (Entry entry : entries) {
      result.putIfAbsent(entry.infoHash(), entry);
    }
    return result;
  }

  /** Apply only this service's changes to the latest list. Keep the lock file stable across atomic replaces. */
  synchronized void commit(List<Entry> previous, List<Entry> updated) throws IOException {
    var before = index(previous);
    var after = index(updated);
    WRITERS.lock();
    try {
      Files.createDirectories(file.getParent());
      try (var channel = FileChannel.open(file.resolveSibling("shares.lock"), StandardOpenOption.CREATE,
          StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); var lock = channel.lock()) {
        var disk = new ShareStore(file.getParent());
        var merged = index(disk.load());
        if (disk.backupRequired && !backupRequired) {
          throw new IOException("The share list became unreadable. Reload the profile before saving.");
        }
        var keys = new java.util.LinkedHashSet<>(before.keySet());
        keys.addAll(after.keySet());
        for (String key : keys) {
          Entry old = before.get(key);
          Entry next = after.get(key);
          Entry current = merged.get(key);
          if (Objects.equals(old, next) || Objects.equals(current, next)) {
            continue;
          }
          if (!Objects.equals(current, old)) {
            throw new IOException("Another writer changed this share. Reload the profile before saving.");
          }
          if (next == null) {
            merged.remove(key);
          } else {
            merged.put(key, next);
          }
        }
        save(List.copyOf(merged.values()));
      }
    } finally {
      WRITERS.unlock();
    }
  }

  // Windows can refuse a replacement while another operation has the destination open.
  synchronized void save(List<Entry> entries) throws IOException {
    List<Object> list = new ArrayList<>();
    for (Entry entry : entries) {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("infoHash", entry.infoHash());
      map.put("root", entry.root());
      map.put("torrent", entry.torrent());
      map.put("bytes", entry.bytes());
      map.put("status", entry.status().name());
      map.put("expiresAt", entry.terms().expiresAt() == null ? null : entry.terms().expiresAt().toString());
      map.put("maxCopies", entry.terms().maxCopies());
      map.put("finished", entry.finished());
      map.put("key", entry.key());
      map.put("cache", entry.cache());
      list.add(map);
    }
    Path directory = Files.createDirectories(file.getParent());
    // On POSIX, apply owner-only permissions before any private share keys are written.
    if (backupRequired) {
      Path backup = privateFile(directory, ".bak");
      try (var output = Files.newOutputStream(backup)) {
        Files.copy(file, output);
      } catch (IOException failure) {
        Files.deleteIfExists(backup);
        throw failure;
      }
      backupRequired = false;
    }
    Path temp = privateFile(directory, ".tmp");
    try {
      Files.writeString(temp, Json.write(list), StandardCharsets.UTF_8);
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(temp);
    }
  }
}
