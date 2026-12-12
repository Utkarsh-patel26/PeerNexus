package com.example.jtorrent.share;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/** The size and modification time of every regular file of a share, to tell later whether anything changed. */
final class ShareFingerprint {

  private record Stamp(long size, long modifiedMillis) {
  }

  private final Map<String, Stamp> files;

  private ShareFingerprint(Map<String, Stamp> files) {
    this.files = files;
  }

  /**
   * Take the fingerprint of a file or folder (symbolic links are not part of a share and are ignored).
   *
   * @param root the file or folder
   * @return its fingerprint
   * @throws IOException if the tree cannot be read
   */
  static ShareFingerprint capture(Path root) throws IOException {
    Map<String, Stamp> found = new TreeMap<>();
    if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
      try (Stream<Path> walk = Files.walk(root)) {
        for (Path path : (Iterable<Path>) walk::iterator) {
          stamp(root, path, found);
        }
      }
    } else {
      stamp(root.getParent(), root, found);
    }
    return new ShareFingerprint(found);
  }

  private static void stamp(Path base, Path path, Map<String, Stamp> into) throws IOException {
    BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (attrs.isRegularFile()) {
      into.put(base.relativize(path).toString(), new Stamp(attrs.size(), attrs.lastModifiedTime().toMillis()));
    }
  }

  /**
   * What is different from another fingerprint.
   *
   * @param other the fingerprint to compare with
   * @return plain-language differences, empty when nothing changed
   */
  List<String> differences(ShareFingerprint other) {
    List<String> result = new ArrayList<>();
    for (Map.Entry<String, Stamp> entry : files.entrySet()) {
      Stamp now = other.files.get(entry.getKey());
      if (now == null) {
        result.add(entry.getKey() + " is gone");
      } else if (!now.equals(entry.getValue())) {
        result.add(entry.getKey() + " changed");
      }
    }
    return result;
  }
}
