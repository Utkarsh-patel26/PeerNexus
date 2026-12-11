package com.example.jtorrent.logging;

import com.example.jtorrent.config.Config;
import java.nio.file.Path;
import java.util.Locale;

/** Applies the log level and log file of the configuration to the logger. */
public final class LoggingSettings {

  private LoggingSettings() {
  }

  /**
   * Parse a level name.
   *
   * @param name TRACE, DEBUG, INFO, WARN or ERROR in any case
   * @return the level
   * @throws IllegalArgumentException if the name is not a level
   */
  public static Logger.LogLevel parseLevel(String name) {
    try {
      return Logger.LogLevel.valueOf(String.valueOf(name).trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "Unknown log level \"" + name + "\"; use TRACE, DEBUG, INFO, WARN or ERROR");
    }
  }

  /**
   * Make the logger follow the configuration: the level takes effect at once, and the file (with its directory) is
   * created on the first line written; a null or empty log file switches file logging off.
   *
   * @param config configuration
   * @throws IllegalArgumentException if the level is unknown (nothing is changed then)
   */
  public static void apply(Config config) {
    Logger.LogLevel level = parseLevel(config.getLogLevel());
    String file = config.getLogFile();
    Logger.setGlobalLevel(level);
    Logger.setLogFile(file == null || file.isBlank() ? null : Path.of(file),
        config.getLogMaxFileKB() * 1024L, config.getLogBackupCount());
  }
}
