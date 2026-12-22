package com.example.jtorrent.parser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * File entry in a torrent.
 */
public class FileEntry {

  private final List<String> pathComponents;
  private final List<byte[]> pathComponentsRaw;
  private final long length;
  private final List<String> originalComponents;
  private final boolean originalPathAmbiguous;
  private boolean padding;

  /**
   * Create a new file entry.
   *
   * @param pathComponents    the path components as strings
   * @param pathComponentsRaw the path components as raw bytes
   * @param length            the file length in bytes
   */
  public FileEntry(List<String> pathComponents, List<byte[]> pathComponentsRaw, long length) {
    this(pathComponents, pathComponentsRaw, length, pathComponents);
  }

  /**
   * Create a file entry whose path was changed to suit the system it is written on.
   *
   * @param pathComponents the safe path components
   * @param pathComponentsRaw the original path components as raw bytes
   * @param length the file length in bytes
   * @param originalComponents the path components as the torrent names them
   */
  public FileEntry(List<String> pathComponents, List<byte[]> pathComponentsRaw, long length,
      List<String> originalComponents) {
    this(pathComponents, pathComponentsRaw, length, originalComponents, false);
  }

  FileEntry(List<String> pathComponents, List<byte[]> pathComponentsRaw, long length,
      List<String> originalComponents, boolean originalPathAmbiguous) {
    this.pathComponents = pathComponents;
    this.pathComponentsRaw = pathComponentsRaw;
    this.length = length;
    this.originalComponents = originalComponents;
    this.originalPathAmbiguous = originalPathAmbiguous;
  }

  /**
   * Convenience constructor for creating a file entry from a path string.
   *
   * @param path   the file path (using / as separator)
   * @param length the file length in bytes
   */
  public FileEntry(String path, long length) {
    String[] parts = path.split("/");
    this.pathComponents = new ArrayList<>();
    this.pathComponentsRaw = new ArrayList<>();
    for (String part : parts) {
      this.pathComponents.add(part);
      this.pathComponentsRaw.add(part.getBytes(StandardCharsets.UTF_8));
    }
    this.length = length;
    this.originalComponents = this.pathComponents;
    this.originalPathAmbiguous = false;
  }

  /**
   * Get the path components as strings.
   *
   * @return list of path components
   */
  public List<String> pathComponents() {
    return pathComponents;
  }

  /**
   * Get the path components as raw bytes (for non-UTF8 filenames).
   *
   * @return list of raw byte arrays
   */
  public List<byte[]> pathComponentsRaw() {
    return pathComponentsRaw;
  }

  /**
   * Get the full path as a string.
   *
   * @return the file path
   */
  public String path() {
    return pathComponents.size() == 1 ? pathComponents.get(0) : String.join("/", pathComponents);
  }

  /**
   * The path as the torrent names it, before it was made safe for this system.
   *
   * @return the original path
   */
  public String originalPath() {
    return String.join("/", originalComponents);
  }

  /** Whether a previously seeded file may still live under its original name. */
  public boolean canUseOriginalPath() {
    return !originalPathAmbiguous && !originalComponents.equals(pathComponents);
  }

  /** Mark this entry as zeros that only align the next file to a piece (BEP 47). */
  FileEntry asPadding() {
    padding = true;
    return this;
  }

  /** Whether this entry is only zeros between files. It is never stored or offered as a file. */
  public boolean isPadding() {
    return padding;
  }

  /**
   * Get the file length.
   *
   * @return length in bytes
   */
  public long length() {
    return length;
  }

  @Override
  public String toString() {
    return path() + " (" + length + " bytes)";
  }
}
