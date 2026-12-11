package com.example.jtorrent.gui.presenter;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Reads what has been appended to the log file since the last poll, for the log viewer. A file that got shorter (rotated or
 * truncated) is read again from its start. A line that is still being written is returned once it is complete. Lines
 * that do not start a log entry (stack traces) take the level of the entry they belong to. No JavaFX.
 */
public final class LogTailer {

  private static final Set<String> LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR");
  private static final List<String> ORDER = List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR");

  /**
   * One line of the log.
   *
   * @param level TRACE, DEBUG, INFO, WARN or ERROR; the level of the entry a continuation line belongs to
   * @param text the line as written
   */
  public record Line(String level, String text) {
  }

  private final Path file;
  private final int maxLines;
  private long position;
  private String currentLevel = "INFO";

  /**
   * Create a tailer.
   *
   * @param file the log file (it may not exist yet)
   * @param maxLines most lines returned by one poll, the last ones
   */
  public LogTailer(Path file, int maxLines) {
    this.file = file;
    this.maxLines = Math.max(1, maxLines);
  }

  /**
   * The complete lines written since the last poll.
   *
   * @return lines, oldest first, at most the buffer size
   */
  public synchronized List<Line> poll() {
    List<Line> lines = new ArrayList<>();
    try {
      if (file == null || !Files.exists(file)) {
        return lines;
      }
      long length = Files.size(file);
      if (length < position) {
        position = 0;
        currentLevel = "INFO";
      }
      if (length == position) {
        return lines;
      }
      byte[] bytes = new byte[(int) Math.min(length - position, 8L * 1024 * 1024)];
      try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
        in.seek(position);
        in.readFully(bytes);
      }
      int end = bytes.length;
      while (end > 0 && bytes[end - 1] != '\n') {
        end--;
      }
      position += end;
      String text = new String(bytes, 0, end, StandardCharsets.UTF_8);
      for (String raw : text.split("\n", -1)) {
        if (raw.isEmpty()) {
          continue;
        }
        String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
        String level = levelOf(line);
        if (level != null) {
          currentLevel = level;
        }
        lines.add(new Line(currentLevel, line));
      }
    } catch (IOException e) {
      return lines;
    }
    return lines.size() > maxLines ? new ArrayList<>(lines.subList(lines.size() - maxLines, lines.size())) : lines;
  }

  /** The level of a line that starts a log entry ("2026-12-11 10:00:00.000 [WARN ] ..."), null for other lines. */
  private static String levelOf(String line) {
    int open = line.indexOf('[');
    if (open < 19 || open > 26) {
      return null;
    }
    int close = line.indexOf(']', open);
    if (close < 0) {
      return null;
    }
    String level = line.substring(open + 1, close).trim();
    return LEVELS.contains(level) ? level : null;
  }

  /**
   * Keep the lines at or above a level that contain a text.
   *
   * @param lines the lines
   * @param minLevel lowest level shown
   * @param text text the line must contain (ignoring case), blank for any
   * @return the matching lines
   */
  public static List<Line> filter(List<Line> lines, String minLevel, String text) {
    int min = Math.max(0, ORDER.indexOf(minLevel));
    String needle = text == null ? "" : text.trim().toLowerCase();
    List<Line> kept = new ArrayList<>();
    for (Line line : lines) {
      if (ORDER.indexOf(line.level()) >= min && (needle.isEmpty() || line.text().toLowerCase().contains(needle))) {
        kept.add(line);
      }
    }
    return kept;
  }
}
