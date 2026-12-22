package com.example.jtorrent.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Where the application's settings live on disk: the one file the app loads at start and the settings dialog saves to. */
public final class ConfigStore {

  /** The settings file next to the application. */
  public static final Path DEFAULT_FILE = java.nio.file.Paths.get("config.json");

  private final Path file;
  private boolean observed;
  private String lastContents;

  public ConfigStore(Path file) {
    this.file = file;
  }

  public Path file() {
    return file;
  }

  /**
   * Load the settings, or the defaults when the file does not exist yet. A file that exists but cannot be read is an
   * error, never a silent fall back to defaults.
   *
   * @return configuration
   * @throws IOException if the file exists and cannot be read or parsed
   */
  public synchronized Config load() throws IOException {
    String contents = readCurrent();
    Config config = contents == null ? new Config() : Config.fromJson(contents);
    lastContents = contents;
    observed = true;
    return config;
  }

  private String readCurrent() throws IOException {
    if (Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    try {
      return Files.readString(file, StandardCharsets.UTF_8);
    } catch (java.nio.file.FileSystemException e) {
      // Linux cannot say whether a file below a plain file exists; there is none, and saving will report why
      Path parent = file.toAbsolutePath().getParent();
      if (parent != null && Files.exists(parent) && !Files.isDirectory(parent)) {
        return null;
      }
      throw e;
    }
  }

  /**
   * Save the settings (written to a temporary file and moved into place, so a crash cannot leave half a file).
   *
   * @param config settings to save
   * @throws IOException if the file cannot be written
   */
  public synchronized void save(Config config) throws IOException {
    Path target = file.toAbsolutePath();
    Path parent = target.getParent();
    if (parent == null) {
      throw new IOException("Configuration must name a file: " + target);
    }
    Files.createDirectories(parent);
    Path temp = Files.createTempFile(parent, "config", ".tmp");
    try {
      String contents = config.toJson();
      Files.writeString(temp, contents, StandardCharsets.UTF_8);
      if (observed && !java.util.Objects.equals(lastContents, readCurrent())) {
        throw new IOException("Settings changed on disk. Restart PeerNexus to load them before editing again.");
      }
      try {
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
      }
      lastContents = contents;
      observed = true;
    } finally {
      Files.deleteIfExists(temp);
    }
  }
}
