package com.example.jtorrent.share;

import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The shares a node has made, kept in the state directory so they are still there after a restart. */
final class ShareStore {

  /** One remembered share. */
  record Entry(String infoHash, String root, String torrent, long bytes, ShareStatus status, ShareTerms terms,
      int finished, String key, String cache) {
  }

  private final Path file;

  ShareStore(Path stateDirectory) {
    this.file = stateDirectory.resolve("shares.json");
  }

  List<Entry> load() {
    if (!Files.isRegularFile(file)) {
      return List.of();
    }
    try {
      Object parsed = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
      List<Entry> entries = new ArrayList<>();
      if (parsed instanceof List<?> list) {
        for (Object item : list) {
          if (item instanceof Map<?, ?> map) {
            entries.add(read(map));
          }
        }
      }
      return entries;
    } catch (IOException | RuntimeException e) {
      return List.of(); // an unreadable list is not worth stopping for: the shares can be made again
    }
  }

  private static Entry read(Map<?, ?> map) {
    String expires = map.get("expiresAt") instanceof String text ? text : null;
    int max = map.get("maxCopies") instanceof Number number ? number.intValue() : 0;
    int finished = map.get("finished") instanceof Number number ? number.intValue() : 0;
    return new Entry(String.valueOf(map.get("infoHash")), String.valueOf(map.get("root")),
        String.valueOf(map.get("torrent")), map.get("bytes") instanceof Number number ? number.longValue() : 0,
        ShareStatus.valueOf(String.valueOf(map.get("status"))),
        new ShareTerms(expires == null ? null : Instant.parse(expires), max), finished,
        map.get("key") instanceof String key ? key : null, map.get("cache") instanceof String cache ? cache : null);
  }

  void save(List<Entry> entries) throws IOException {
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
    Files.createDirectories(file.getParent());
    Path temp = file.resolveSibling("shares.json.tmp");
    Files.writeString(temp, Json.write(list), StandardCharsets.UTF_8);
    try {
      // it holds the keys of private shares: readable by this user only (best effort where the file system has no modes)
      Files.setPosixFilePermissions(temp, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    } catch (UnsupportedOperationException | IOException e) {
      // no POSIX permissions here
    }
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
  }
}
