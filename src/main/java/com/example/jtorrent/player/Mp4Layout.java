package com.example.jtorrent.player;

import java.nio.charset.StandardCharsets;

/**
 * Where the index of an MP4 file (its {@code moov} box) is. A file whose index is at the end cannot start playing until
 * the end has been fetched, so the player asks for the end first.
 *
 * @param mp4 whether the file looks like an MP4 or QuickTime file
 * @param moovOffset where the {@code moov} box starts, or -1 when none was found
 * @param moovLength its length in bytes
 * @param moovAfterMedia whether the index comes after the media data (the "fast start" flag was not set)
 */
public record Mp4Layout(boolean mp4, long moovOffset, long moovLength, boolean moovAfterMedia) {

  /** Reads bytes of the file, waiting for the data to arrive when it is still being downloaded. */
  public interface RangeSource {
    /**
     * Read bytes.
     *
     * @param offset where
     * @param length how many (fewer come back at the end of the file)
     * @return the bytes
     * @throws Exception if the bytes cannot be had
     */
    byte[] read(long offset, int length) throws Exception;
  }

  private static final int MAX_BOXES = 256;

  /**
   * Walk the top-level boxes of the file by reading only their headers.
   *
   * @param source reads the file
   * @param fileSize the size of the file
   * @return the layout
   * @throws Exception if a header cannot be read
   */
  public static Mp4Layout inspect(RangeSource source, long fileSize) throws Exception {
    long position = 0;
    boolean sawMedia = false;
    boolean boxSeen = false;
    for (int box = 0; box < MAX_BOXES && position + 8 <= fileSize; box++) {
      byte[] header = source.read(position, (int) Math.min(16, fileSize - position));
      if (header.length < 8) {
        break;
      }
      String type = new String(header, 4, 4, StandardCharsets.ISO_8859_1);
      if (box == 0 && !isFirstBox(type)) {
        return new Mp4Layout(false, -1, 0, false);
      }
      long size = u32(header, 0);
      if (size == 1) {
        if (header.length < 16) {
          break;
        }
        size = u64(header, 8);
      } else if (size == 0) {
        size = fileSize - position;
      }
      if (size < 8) {
        break;
      }
      boxSeen = true;
      if (type.equals("moov")) {
        return new Mp4Layout(true, position, size, sawMedia);
      }
      if (type.equals("mdat")) {
        sawMedia = true;
      }
      position += size;
    }
    return new Mp4Layout(boxSeen, -1, 0, false);
  }

  private static boolean isFirstBox(String type) {
    return switch (type) {
      case "ftyp", "moov", "mdat", "wide", "free", "skip", "styp", "pnot" -> true;
      default -> false;
    };
  }

  private static long u32(byte[] bytes, int at) {
    return ((bytes[at] & 0xFFL) << 24) | ((bytes[at + 1] & 0xFFL) << 16) | ((bytes[at + 2] & 0xFFL) << 8)
        | (bytes[at + 3] & 0xFFL);
  }

  private static long u64(byte[] bytes, int at) {
    return (u32(bytes, at) << 32) | u32(bytes, at + 4);
  }
}
