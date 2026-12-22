package com.example.jtorrent.share;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The size and modification time of every regular file of a share, to tell later whether anything changed. */
final class ShareFingerprint {

  private record Stamp(long size, FileTime modified) {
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
    // The walker already acquired these attributes. Keep its no-follow policy and timestamp precision.
    Files.walkFileTree(root, new SimpleFileVisitor<>() {
      @Override
      public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
        if (attrs.isRegularFile()) {
          Path name = path.equals(root) ? path.getFileName() : root.relativize(path);
          found.put(name.toString(), new Stamp(attrs.size(), attrs.lastModifiedTime()));
        }
        return FileVisitResult.CONTINUE;
      }
    });
    return new ShareFingerprint(found);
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
