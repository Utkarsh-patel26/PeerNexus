package com.example.jtorrent.logging;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Structured logging system.
 */
public class Logger {

  private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

  private static final ConcurrentMap<String, Logger> LOGGERS = new ConcurrentHashMap<>();
  private static volatile LogLevel globalLevel = LogLevel.INFO;
  private static volatile Path logFile = null;
  private static volatile RotatingFileLogger fileSink = null;
  private static volatile boolean consoleEnabled = true;

  private final String name;

  /**
   * Log levels in order of severity.
   */
  public enum LogLevel {
    TRACE(0),
    DEBUG(1),
    INFO(2),
    WARN(3),
    ERROR(4);

    private final int severity;

    LogLevel(int severity) {
      this.severity = severity;
    }

    public int getSeverity() {
      return severity;
    }

    public static LogLevel fromString(String level) {
      try {
        return LogLevel.valueOf(level.toUpperCase());
      } catch (IllegalArgumentException e) {
        return INFO;
      }
    }
  }

  public static Logger getLogger(Class<?> clazz) {
    return getLogger(clazz.getSimpleName());
  }

  public static Logger getLogger(String name) {
    return LOGGERS.computeIfAbsent(name, Logger::new);
  }

  public static void setGlobalLevel(LogLevel level) {
    globalLevel = level;
  }

  public static void setGlobalLevel(String level) {
    globalLevel = LogLevel.fromString(level);
  }

  public static LogLevel getGlobalLevel() {
    return globalLevel;
  }

  public static Path getLogFile() {
    return logFile;
  }

  /**
   * Write to a log file with the default rotation (10 MB, 5 files); null switches file logging off.
   *
   * @param path the live file
   */
  public static void setLogFile(Path path) {
    setLogFile(path, 10L * 1024 * 1024, 5);
  }

  /**
   * Write to a rotating log file; null switches file logging off.
   *
   * @param path the live file
   * @param maxFileBytes size at which it is rotated
   * @param backupCount rotated files kept
   */
  public static synchronized void setLogFile(Path path, long maxFileBytes, int backupCount) {
    RotatingFileLogger old = fileSink;
    fileSink = null;
    logFile = null;
    if (old != null) {
      old.close();
    }
    if (path == null) {
      return;
    }
    try {
      fileSink = new RotatingFileLogger(path, maxFileBytes, backupCount);
      logFile = path;
    } catch (IOException e) {
      System.err.println("Cannot open log file " + path + ": " + e.getMessage());
    }
  }

  public static void setConsoleEnabled(boolean enabled) {
    consoleEnabled = enabled;
  }

  private Logger(String name) {
    this.name = name;
  }

  public void trace(String message, Object... args) {
    log(LogLevel.TRACE, message, null, args);
  }

  public void debug(String message, Object... args) {
    log(LogLevel.DEBUG, message, null, args);
  }

  public void info(String message, Object... args) {
    log(LogLevel.INFO, message, null, args);
  }

  public void warn(String message, Object... args) {
    log(LogLevel.WARN, message, null, args);
  }

  public void error(String message, Object... args) {
    log(LogLevel.ERROR, message, null, args);
  }

  public void error(String message, Throwable throwable, Object... args) {
    log(LogLevel.ERROR, message, throwable, args);
  }

  public boolean isTraceEnabled() {
    return globalLevel.getSeverity() <= LogLevel.TRACE.getSeverity();
  }

  public boolean isDebugEnabled() {
    return globalLevel.getSeverity() <= LogLevel.DEBUG.getSeverity();
  }

  /**
   * Check if info logging is enabled.
   *
   * @return true if enabled
   */
  public boolean isInfoEnabled() {
    return globalLevel.getSeverity() <= LogLevel.INFO.getSeverity();
  }

  /**
   * Internal log method.
   */
  private void log(LogLevel level, String message, Throwable throwable, Object... args) {
    if (level.getSeverity() < globalLevel.getSeverity()) {
      return;
    }

    String formattedMessage = formatMessage(message, args);
    String logEntry = formatLogEntry(level, formattedMessage, throwable);

    // Write to console
    if (consoleEnabled) {
      if (level.getSeverity() >= LogLevel.WARN.getSeverity()) {
        System.err.println(logEntry);
      } else {
        System.out.println(logEntry);
      }
    }

    // Write to file
    RotatingFileLogger sink = fileSink;
    if (sink != null) {
      sink.log(level, name, formattedMessage, throwable);
    }
  }

  /**
   * Format log message with arguments.
   */
  private String formatMessage(String message, Object... args) {
    if (args.length == 0) {
      return message;
    }
    try {
      return String.format(message, args);
    } catch (Exception e) {
      return message + " [FORMAT ERROR: " + e.getMessage() + "]";
    }
  }

  /**
   * Format complete log entry.
   */
  private String formatLogEntry(LogLevel level, String message, Throwable throwable) {
    StringBuilder sb = new StringBuilder();

    // Timestamp
    sb.append(LocalDateTime.now().format(TIMESTAMP_FORMAT));
    sb.append(" ");

    // Level
    sb.append(String.format("[%-5s]", level.name()));
    sb.append(" ");

    // Logger name
    sb.append(String.format("[%s]", name));
    sb.append(" ");

    // Message
    sb.append(message);

    // Exception
    if (throwable != null) {
      sb.append("\n");
      sb.append(getStackTrace(throwable));
    }

    return sb.toString();
  }

  /**
   * Get stack trace as string.
   */
  private String getStackTrace(Throwable throwable) {
    StringWriter sw = new StringWriter();
    PrintWriter pw = new PrintWriter(sw);
    throwable.printStackTrace(pw);
    return sw.toString();
  }

  /**
   * Create a metrics logger for performance tracking.
   *
   * @return metrics logger
   */
  public MetricsLogger metrics() {
    return new MetricsLogger(this);
  }

  /**
   * Metrics logger for performance tracking.
   */
  public static class MetricsLogger {
    private final Logger logger;
    private final long startTime;

    MetricsLogger(Logger logger) {
      this.logger = logger;
      this.startTime = System.nanoTime();
    }

    /**
     * Log operation completion with duration.
     *
     * @param operation operation name
     */
    public void log(String operation) {
      long duration = System.nanoTime() - startTime;
      double durationMs = duration / 1_000_000.0;
      logger.debug("METRIC: %s completed in %.2f ms", operation, durationMs);
    }

    /**
     * Log operation completion with custom message.
     *
     * @param operation operation name
     * @param message   additional message
     * @param args      format arguments
     */
    public void log(String operation, String message, Object... args) {
      long duration = System.nanoTime() - startTime;
      double durationMs = duration / 1_000_000.0;
      String formatted = String.format(message, args);
      logger.debug("METRIC: %s completed in %.2f ms - %s", operation, durationMs, formatted);
    }
  }
}
