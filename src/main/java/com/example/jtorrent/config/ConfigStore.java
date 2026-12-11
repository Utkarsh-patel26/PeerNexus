package com.example.jtorrent.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Where the application's settings live on disk: the one file the app loads at start and the settings dialog saves to. */
public final class ConfigStore {

  /** The settings file next to the application. */
  public static final Path DEFAULT_FILE = java.nio.file.Paths.get("config.json");

  private final Path file;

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
  public Config load() throws IOException {
    if (!Files.exists(file)) {
      return new Config();
    }
    return Config.fromFile(file);
  }

  /**
   * Save the settings (written to a temporary file and moved into place, so a crash cannot leave half a file).
   *
   * @param config settings to save
   * @throws IOException if the file cannot be written
   */
  public void save(Config config) throws IOException {
    Path parent = file.toAbsolutePath().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    Path temp = Files.createTempFile(parent, "config", ".tmp");
    Files.writeString(temp, config.toJson(), StandardCharsets.UTF_8);
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
  }
}
