package com.example.jtorrent.parser;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns the file paths of a torrent into names the target system accepts, and refuses the ones it must not write
 * (anything that would leave the download folder).
 *
 * <p>
 * Windows is the strictest system: it refuses {@code <>:"/\|?*} and control characters, the device names (CON, PRN, AUX,
 * NUL, COM1-9, LPT1-9, with or without an extension), and names that end in a dot or a space, and it limits a path to
 * 260 characters. Unicode is composed (NFC) where the system treats names as text (Windows, macOS) and left alone on
 * Linux, where a name is a sequence of bytes and a file that was shared as it is must be found under the same name.
 */
public final class PathSanitizer {

  /** The systems with their own rules for names. */
  public enum TargetOs {
    WINDOWS, MACOS, LINUX;

    /**
     * The system this program runs on.
     *
     * @return the target
     */
    public static TargetOs current() {
      String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
      if (name.contains("win")) {
        return WINDOWS;
      }
      return name.contains("mac") || name.contains("darwin") ? MACOS : LINUX;
    }
  }

  /** The sanitised paths (same order as the input) and the original path of every one that changed. */
  public record Result(List<List<String>> paths, Map<String, String> changed) {
  }

  static final int MAX_NAME = 255;
  static final int WINDOWS_MAX_PATH = 240;
  static final int OTHER_MAX_PATH = 3000;
  private static final int MIN_CUT = 12;
  private static final int MAX_EXTENSION = 16;
  private static final Pattern DRIVE = Pattern.compile("^[A-Za-z]:.*", Pattern.DOTALL);
  private static final Pattern DEVICE = Pattern.compile("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$");

  private PathSanitizer() {
  }

  /**
   * One file path.
   *
   * @param components the folders and the file name
   * @param os the system the files are written on
   * @return the safe path
   * @throws UnsafePathException for a path that leaves the folder, is absolute or has a drive letter
   */
  public static List<String> path(List<String> components, TargetOs os) {
    if (components.isEmpty()) {
      throw new UnsafePathException("A file has no path");
    }
    List<String> safe = new ArrayList<>();
    for (int i = 0; i < components.size(); i++) {
      safe.add(component(components.get(i), os, i == 0));
    }
    return fitPath(safe, components, os);
  }

  /**
   * One name (a single folder or file name).
   *
   * @param name the name
   * @param os the system
   * @return the safe name, never empty
   * @throws UnsafePathException for ".", "..", an empty name or one with a separator or NUL
   */
  public static String name(String name, TargetOs os) {
    return component(name, os, true);
  }

  private static String component(String raw, TargetOs os, boolean first) {
    if (raw == null || raw.isEmpty()) {
      throw new UnsafePathException("A path has an empty name");
    }
    if (raw.indexOf('\0') >= 0 || raw.indexOf('/') >= 0) {
      throw new UnsafePathException("A path has a name with a separator or NUL in it");
    }
    if (raw.equals(".") || raw.equals("..")) {
      throw new UnsafePathException("A path goes up or stays in place (" + raw + ")");
    }
    if (first && (DRIVE.matcher(raw).matches() || raw.startsWith("\\\\"))) {
      throw new UnsafePathException("A path starts with a drive letter or a network share");
    }
    StringBuilder out = new StringBuilder(raw.length());
    for (int i = 0; i < raw.length(); i++) {
      char c = raw.charAt(i);
      boolean control = c < 0x20 || c == 0x7f;
      boolean windowsBad = os == TargetOs.WINDOWS && "<>:\"|?*\\".indexOf(c) >= 0;
      out.append(control || windowsBad ? '_' : c);
    }
    String name = out.toString();
    if (os != TargetOs.LINUX) {
      name = Normalizer.normalize(name, Normalizer.Form.NFC);
    }
    if (os == TargetOs.WINDOWS) {
      int end = name.length();
      while (end > 0 && (name.charAt(end - 1) == '.' || name.charAt(end - 1) == ' ')) {
        end--;
      }
      name = end == 0 ? "_" : name.substring(0, end);
      int dot = name.indexOf('.');
      String stem = (dot < 0 ? name : name.substring(0, dot)).stripTrailing();
      if (DEVICE.matcher(stem).matches()) {
        name = "_" + name;
      }
    }
    return length(name, os) > MAX_NAME ? cut(name, MAX_NAME, os, raw) : name;
  }

  private static int length(String name, TargetOs os) {
    return os == TargetOs.WINDOWS ? name.length() : name.getBytes(StandardCharsets.UTF_8).length;
  }

  /** Cut a name to the limit, keeping a short extension, with a suffix from the original so cut names stay distinct. */
  private static String cut(String name, int limit, TargetOs os, String original) {
    String suffix = "~" + hash(original);
    int dot = name.lastIndexOf('.');
    String ext = dot > 0 && name.length() - dot <= MAX_EXTENSION ? name.substring(dot) : "";
    String stem = ext.isEmpty() ? name : name.substring(0, dot);
    if (limit - length(ext, os) - suffix.length() < 3) {
      ext = "";
      stem = name;
    }
    int budget = limit - length(ext, os) - suffix.length();
    StringBuilder out = new StringBuilder();
    int used = 0;
    for (int i = 0; i < stem.length();) {
      int cp = stem.codePointAt(i);
      String piece = new String(Character.toChars(cp));
      int pieceLength = length(piece, os);
      if (used + pieceLength > budget) {
        break;
      }
      out.append(piece);
      used += pieceLength;
      i += Character.charCount(cp);
    }
    return out + suffix + ext;
  }

  private static List<String> fitPath(List<String> safe, List<String> original, TargetOs os) {
    int limit = os == TargetOs.WINDOWS ? WINDOWS_MAX_PATH : OTHER_MAX_PATH;
    List<String> fitted = new ArrayList<>(safe);
    String originalJoined = String.join("/", original);
    while (String.join("/", fitted).length() > limit) {
      int longest = 0;
      for (int i = 1; i < fitted.size(); i++) {
        if (fitted.get(i).length() > fitted.get(longest).length()) {
          longest = i;
        }
      }
      String name = fitted.get(longest);
      int excess = String.join("/", fitted).length() - limit;
      int target = Math.max(MIN_CUT, name.length() - excess);
      if (target >= name.length()) {
        throw new UnsafePathException("A path is too long for this system even when its names are shortened");
      }
      fitted.set(longest, cut(name, target, os, originalJoined + "#" + longest));
    }
    return fitted;
  }

  /**
   * All the files of a torrent: each path made safe, and no two paths the same afterwards.
   *
   * @param files the paths
   * @param os the system the files are written on
   * @return the safe paths and which ones changed
   * @throws UnsafePathException if any path is unsafe
   */
  public static Result all(List<List<String>> files, TargetOs os) {
    List<List<String>> safe = new ArrayList<>();
    for (List<String> file : files) {
      safe.add(path(file, os));
    }
    boolean caseless = os != TargetOs.LINUX;
    Set<String> taken = new HashSet<>();
    List<List<String>> result = new ArrayList<>(safe);
    // names that were already fine keep them; the ones that had to change make way
    for (int pass = 0; pass < 2; pass++) {
      for (int i = 0; i < files.size(); i++) {
        boolean unchanged = safe.get(i).equals(files.get(i));
        if (unchanged != (pass == 0)) {
          continue;
        }
        List<String> candidate = safe.get(i);
        int attempt = 0;
        while (!taken.add(key(candidate, caseless))) {
          candidate = withSuffix(safe.get(i), "~" + hash(String.join("/", files.get(i)) + "#" + attempt++));
        }
        result.set(i, candidate);
      }
    }
    Map<String, String> changed = new LinkedHashMap<>();
    for (int i = 0; i < files.size(); i++) {
      if (!result.get(i).equals(files.get(i))) {
        changed.put(String.join("/", files.get(i)), String.join("/", result.get(i)));
      }
    }
    return new Result(result, changed);
  }

  private static String key(List<String> path, boolean caseless) {
    String joined = String.join("/", path);
    return caseless ? joined.toLowerCase(Locale.ROOT) : joined;
  }

  private static List<String> withSuffix(List<String> path, String suffix) {
    List<String> out = new ArrayList<>(path);
    String last = out.get(out.size() - 1);
    int dot = last.lastIndexOf('.');
    boolean hasExt = dot > 0 && last.length() - dot <= MAX_EXTENSION;
    out.set(out.size() - 1, hasExt ? last.substring(0, dot) + suffix + last.substring(dot) : last + suffix);
    return out;
  }

  private static String hash(String text) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder();
      for (int i = 0; i < 4; i++) {
        hex.append(String.format("%02x", digest[i]));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
