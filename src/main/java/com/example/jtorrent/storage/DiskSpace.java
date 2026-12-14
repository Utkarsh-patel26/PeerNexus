package com.example.jtorrent.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** How many bytes can still be written under a directory (it need not exist yet). */
@FunctionalInterface
public interface DiskSpace {

  /** The space of the file system the program is running on. */
  DiskSpace SYSTEM = path -> {
    Path existing = path.toAbsolutePath();
    while (existing != null && !Files.exists(existing)) {
      existing = existing.getParent();
    }
    if (existing == null) {
      throw new IOException("No part of " + path + " exists, so its free space is unknown");
    }
    return Files.getFileStore(existing).getUsableSpace();
  };

  /**
   * Free space.
   *
   * @param directory where the files will go
   * @return usable bytes
   * @throws IOException if it cannot be determined
   */
  long usableBytes(Path directory) throws IOException;
}
