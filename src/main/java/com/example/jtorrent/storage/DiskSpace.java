package com.example.jtorrent.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** How many bytes can still be written under a directory (it need not exist yet). */
@FunctionalInterface
public interface DiskSpace {

  /** Probe the destination or its nearest existing parent without hiding permission errors. */
  DiskSpace SYSTEM = path -> {
    for (Path existing = path.toAbsolutePath(); existing != null; existing = existing.getParent()) {
      try {
        if (!Files.readAttributes(existing, java.nio.file.attribute.BasicFileAttributes.class).isDirectory()) {
          throw new IOException("Download destination is not a directory: " + existing);
        }
      } catch (java.nio.file.NoSuchFileException absent) {
        continue;
      } catch (java.nio.file.AccessDeniedException denied) {
        throw new IOException("Permission denied checking the download folder: " + existing, denied);
      }
      var store = Files.getFileStore(existing);
      if (store.isReadOnly() || !Files.isWritable(existing)) {
        throw new IOException("No write access to the download folder: " + existing);
      }
      return store.getUsableSpace();
    }
    throw new IOException("Destination unavailable. Reconnect the drive or choose another folder: " + path);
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
