package com.example.jtorrent.support;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Random;

/** Builds the box structure of an MP4 file (not playable video: only the layout a player or a parser sees). */
public final class Mp4Builder {

  private Mp4Builder() {
  }

  private static void box(ByteArrayOutputStream out, String type, byte[] payload) {
    int size = 8 + payload.length;
    out.write(size >>> 24);
    out.write(size >>> 16);
    out.write(size >>> 8);
    out.write(size);
    out.writeBytes(type.getBytes(StandardCharsets.ISO_8859_1));
    out.writeBytes(payload);
  }

  private static byte[] filler(int length, long seed) {
    byte[] bytes = new byte[length];
    new Random(seed).nextBytes(bytes);
    return bytes;
  }

  private static byte[] ftyp() {
    return "isom\0\0\2\0isomiso2mp41".getBytes(StandardCharsets.ISO_8859_1);
  }

  /**
   * A file whose index comes after the media data: ftyp, mdat, moov.
   *
   * @param mediaBytes the size of the media data
   * @param indexBytes the size of the index
   * @return the file
   */
  public static byte[] indexAtEnd(int mediaBytes, int indexBytes) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    box(out, "ftyp", ftyp());
    box(out, "mdat", filler(mediaBytes, 1));
    box(out, "moov", filler(indexBytes, 2));
    return out.toByteArray();
  }

  /**
   * A "fast start" file whose index comes first: ftyp, moov, mdat.
   *
   * @param mediaBytes the size of the media data
   * @param indexBytes the size of the index
   * @return the file
   */
  public static byte[] indexFirst(int mediaBytes, int indexBytes) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    box(out, "ftyp", ftyp());
    box(out, "moov", filler(indexBytes, 2));
    box(out, "mdat", filler(mediaBytes, 1));
    return out.toByteArray();
  }

  /**
   * An index at the end with a free box before it and a media box that states its size in 64 bits.
   *
   * @param mediaBytes the size of the media data
   * @param indexBytes the size of the index
   * @return the file
   */
  public static byte[] indexAtEndWithLargeSizeBox(int mediaBytes, int indexBytes) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    box(out, "ftyp", ftyp());
    box(out, "free", new byte[40]);
    long size = 16L + mediaBytes;
    out.writeBytes(new byte[] {0, 0, 0, 1});
    out.writeBytes("mdat".getBytes(StandardCharsets.ISO_8859_1));
    for (int shift = 56; shift >= 0; shift -= 8) {
      out.write((int) (size >>> shift));
    }
    out.writeBytes(filler(mediaBytes, 1));
    box(out, "moov", filler(indexBytes, 2));
    return out.toByteArray();
  }
}
