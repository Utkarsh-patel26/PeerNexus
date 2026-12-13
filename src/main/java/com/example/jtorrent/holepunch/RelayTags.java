package com.example.jtorrent.holepunch;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.random.RandomGenerator;

/**
 * The 32 opaque bytes a node chooses when it asks a relay for a session to another node. The relay never reads them;
 * the two nodes use them to say what the session is for.
 */
public final class RelayTags {

  private static final byte[] PUNCH = "PNXPUNCH".getBytes(StandardCharsets.US_ASCII);

  private RelayTags() {
  }

  /**
   * A tag asking for a hole punching exchange (the rest is random, so two exchanges never look the same).
   *
   * @param random source of the random part
   * @return 32 bytes
   */
  public static byte[] punch(RandomGenerator random) {
    byte[] tag = new byte[32];
    for (int i = PUNCH.length; i < tag.length; i++) {
      tag[i] = (byte) random.nextInt(256);
    }
    System.arraycopy(PUNCH, 0, tag, 0, PUNCH.length);
    return tag;
  }

  /**
   * Whether a tag asks for a hole punching exchange.
   *
   * @param tag the 32 bytes of a connect request
   * @return true for a punch tag
   */
  public static boolean isPunch(byte[] tag) {
    return tag != null && tag.length >= PUNCH.length && Arrays.equals(Arrays.copyOf(tag, PUNCH.length), PUNCH);
  }
}
