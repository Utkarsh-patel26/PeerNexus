package com.example.jtorrent.share;

import java.util.BitSet;
import java.util.List;
import java.util.Locale;

/** Which files of a torrent to get: what the user types ("1,3-4") and how the list is shown. */
public final class FileChoice {

  private static final int MAX_TEXT = 4096;

  private FileChoice() {
  }

  /**
   * Read a choice.
   *
   * @param text file numbers from 1, comma separated, with ranges ("1,3-4"); empty or "all" means every file
   * @param fileCount how many files the torrent has
   * @return the chosen files, as 0-based indexes
   * @throws IllegalArgumentException with a message the user can act on
   */
  public static BitSet parse(String text, int fileCount) {
    String input = text == null ? "" : text.strip();
    BitSet chosen = new BitSet(fileCount);
    if (input.isEmpty() || input.toLowerCase(Locale.ROOT).equals("all")) {
      chosen.set(0, fileCount);
      return chosen;
    }
    if (input.length() > MAX_TEXT) {
      throw new IllegalArgumentException("That is too long to be a list of file numbers");
    }
    for (String part : input.split(",", -1)) {
      String item = part.strip();
      int dash = item.indexOf('-');
      int from = number(dash < 0 ? item : item.substring(0, dash), item, fileCount);
      int to = dash < 0 ? from : number(item.substring(dash + 1), item, fileCount);
      if (to < from) {
        throw new IllegalArgumentException("'" + item + "' is backwards");
      }
      chosen.set(from - 1, to);
    }
    return chosen;
  }

  private static int number(String text, String item, int fileCount) {
    if (!text.matches("[0-9]{1,9}")) {
      throw new IllegalArgumentException("'" + item + "' is not a file number");
    }
    int value = Integer.parseInt(text);
    if (value < 1) {
      throw new IllegalArgumentException("File numbers start at 1, not " + value);
    }
    if (value > fileCount) {
      throw new IllegalArgumentException("There is no file " + value + ": this torrent has " + fileCount + " files");
    }
    return value;
  }

  /**
   * The lines of the file list.
   *
   * @param paths the file paths in torrent order
   * @param sizes the file sizes in bytes
   * @return one line per file, numbered from 1
   */
  public static List<String> describe(List<String> paths, List<Long> sizes) {
    java.util.ArrayList<String> lines = new java.util.ArrayList<>();
    for (int i = 0; i < paths.size(); i++) {
      lines.add(String.format(Locale.ROOT, "%3d) %s  (%s)", i + 1, paths.get(i), size(sizes.get(i))));
    }
    return lines;
  }

  /**
   * A size for people.
   *
   * @param bytes the size
   * @return for example "1.5 GB"
   */
  public static String size(long bytes) {
    if (bytes < 1024) {
      return bytes + " B";
    }
    String[] units = {"KB", "MB", "GB", "TB", "PB"};
    double value = bytes;
    int unit = -1;
    while (value >= 1024 && unit < units.length - 1) {
      value /= 1024;
      unit++;
    }
    return String.format(Locale.ROOT, "%.1f %s", value, units[unit]);
  }
}
