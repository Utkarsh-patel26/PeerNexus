package com.example.jtorrent.util;

/** RFC 4648 base32, lower case, no padding. Decoding is strict: anything outside the alphabet is rejected. */
public final class Base32 {

  private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";

  private Base32() {
  }

  /**
   * Encode bytes.
   *
   * @param data the bytes
   * @return lower-case base32 without padding
   */
  public static String encode(byte[] data) {
    StringBuilder out = new StringBuilder((data.length * 8 + 4) / 5);
    int buffer = 0;
    int bits = 0;
    for (byte b : data) {
      buffer = (buffer << 8) | (b & 0xFF);
      bits += 8;
      while (bits >= 5) {
        out.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31));
        bits -= 5;
      }
      buffer &= (1 << bits) - 1;
    }
    if (bits > 0) {
      out.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
    }
    return out.toString();
  }

  /**
   * Decode text (either case, padding tolerated only at the end).
   *
   * @param text the text
   * @return the bytes
   * @throws IllegalArgumentException for a character outside the alphabet or an impossible length
   */
  public static byte[] decode(String text) {
    int end = text.length();
    while (end > 0 && text.charAt(end - 1) == '=') {
      end--;
    }
    int remainder = end % 8;
    if (remainder == 1 || remainder == 3 || remainder == 6) {
      throw new IllegalArgumentException("Not a valid base32 length: " + text.length());
    }
    byte[] out = new byte[end * 5 / 8];
    int buffer = 0;
    int bits = 0;
    int index = 0;
    for (int i = 0; i < end; i++) {
      int value = ALPHABET.indexOf(Character.toLowerCase(text.charAt(i)));
      if (value < 0) {
        throw new IllegalArgumentException("Not a base32 character at " + i + ": '" + text.charAt(i) + "'");
      }
      buffer = (buffer << 5) | value;
      bits += 5;
      if (bits >= 8) {
        out[index++] = (byte) (buffer >> (bits - 8));
        bits -= 8;
        buffer &= (1 << bits) - 1;
      }
    }
    return out;
  }
}
