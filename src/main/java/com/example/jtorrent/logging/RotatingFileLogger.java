package com.example.jtorrent.logging;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * The file sink of {@link Logger}. Every entry is written at once (no queue, nothing is dropped). When the live file
 * reaches the size limit it becomes {@code name.1}, older files shift up, and the file beyond the backup count is deleted.
 */
public class RotatingFileLogger implements AutoCloseable {

  private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

  private final Path logFile;
  private final long maxFileBytes;
  private final int backupCount;
  private final Object lock = new Object();
  private BufferedWriter writer;
  private long currentSize;
  private long rotations;
  private boolean rotationFailing;

  /**
   * Open a log file (appending to it if it exists).
   *
   * @param logFile the live file; its directory is created
   * @param maxFileBytes size at which the file is rotated
   * @param backupCount rotated files kept ({@code name.1} ... {@code name.N})
   * @throws IOException if the file cannot be opened
   */
  public RotatingFileLogger(Path logFile, long maxFileBytes, int backupCount) throws IOException {
    this.logFile = logFile;
    this.maxFileBytes = Math.max(1, maxFileBytes);
    this.backupCount = Math.max(1, backupCount);
    if (logFile.getParent() != null) {
      Files.createDirectories(logFile.getParent());
    }
    open();
  }

  private void open() throws IOException {
    currentSize = Files.exists(logFile) ? Files.size(logFile) : 0;
    writer = Files.newBufferedWriter(logFile, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
        StandardOpenOption.APPEND);
  }

  /**
   * Write one entry.
   *
   * @param level level
   * @param loggerName name of the logger
   * @param message the message
   * @param throwable exception whose stack trace follows the entry, may be null
   */
  public void log(Logger.LogLevel level, String loggerName, String message, Throwable throwable) {
    StringBuilder entry = new StringBuilder(String.format("%s [%-5s] [%s] %s",
        LocalDateTime.now().format(TIMESTAMP_FORMAT), level.name(), loggerName, message));
    if (throwable != null) {
      StringWriter trace = new StringWriter();
      throwable.printStackTrace(new PrintWriter(trace));
      entry.append('\n').append(trace.toString().stripTrailing());
    }
    entry.append('\n');
    synchronized (lock) {
      if (writer == null) {
        return;
      }
      try {
        writer.write(entry.toString());
        writer.flush();
        currentSize += entry.toString().getBytes(StandardCharsets.UTF_8).length;
        if (currentSize >= maxFileBytes) {
          rotate();
        }
      } catch (IOException e) {
        System.err.println("Failed to write to log file: " + e.getMessage());
      }
    }
  }

  /**
   * Move the file aside and start a new one. Another program (an indexer, a virus scanner) may hold the file open for a
   * moment, and on Windows it cannot be renamed then: the file is reopened as it is and the rotation is tried again with
   * the next entry, so logging never stops.
   */
  private void rotate() throws IOException {
    writer.close();
    try {
      Files.deleteIfExists(backup(backupCount));
      for (int i = backupCount - 1; i >= 1; i--) {
        if (Files.exists(backup(i))) {
          Files.move(backup(i), backup(i + 1), StandardCopyOption.REPLACE_EXISTING);
        }
      }
      Files.move(logFile, backup(1), StandardCopyOption.REPLACE_EXISTING);
      rotations++;
      rotationFailing = false;
    } catch (IOException e) {
      if (!rotationFailing) {
        System.err.println("Could not rotate the log file now (" + e.getMessage() + "); trying again later");
      }
      rotationFailing = true;
    } finally {
      open();
    }
  }

  private Path backup(int index) {
    return logFile.resolveSibling(logFile.getFileName() + "." + index);
  }

  public Path getLogFile() {
    return logFile;
  }

  /**
   * How often the file has been rotated by this sink.
   *
   * @return rotations
   */
  public long getRotationCount() {
    synchronized (lock) {
      return rotations;
    }
  }

  @Override
  public void close() {
    synchronized (lock) {
      try {
        if (writer != null) {
          writer.close();
        }
      } catch (IOException e) {
        System.err.println("Failed to close log file: " + e.getMessage());
      } finally {
        writer = null;
      }
    }
  }
}
