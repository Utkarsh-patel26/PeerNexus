package com.example.jtorrent.holepunch;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Optional;

/**
 * A message of the punch coordination, sent between the two nodes over a relay session.
 *
 * @param type HELLO or SYNC
 * @param nonce 8 random bytes chosen by the initiator, which tie the probes to this attempt
 * @param candidates the sender's addresses (HELLO only)
 */
public record PunchMessage(int type, byte[] nonce, List<Candidate> candidates) {

  /** The sender's addresses; the initiator's carries the nonce, the answer repeats it. */
  public static final int HELLO = 1;
  /** The initiator has measured the round trip: the receiver starts punching now. */
  public static final int SYNC = 2;
  /** Length of the nonce. */
  public static final int NONCE_LENGTH = 8;

  /**
   * Write the message.
   *
   * @return the bytes
   */
  public byte[] encode() {
    byte[] list = type == HELLO ? Candidate.encode(candidates) : new byte[0];
    ByteBuffer out = ByteBuffer.allocate(1 + NONCE_LENGTH + list.length);
    out.put((byte) type).put(nonce).put(list);
    return out.array();
  }

  /**
   * Read a message from the network.
   *
   * @param data the bytes
   * @return the message, or empty if it is malformed
   */
  public static Optional<PunchMessage> decode(byte[] data) {
    if (data == null || data.length < 1 + NONCE_LENGTH) {
      return Optional.empty();
    }
    ByteBuffer in = ByteBuffer.wrap(data);
    int type = in.get() & 0xff;
    byte[] nonce = new byte[NONCE_LENGTH];
    in.get(nonce);
    try {
      if (type == HELLO) {
        List<Candidate> candidates = Candidate.decode(in);
        return in.hasRemaining() ? Optional.empty() : Optional.of(new PunchMessage(type, nonce, candidates));
      }
      if (type == SYNC && !in.hasRemaining()) {
        return Optional.of(new PunchMessage(type, nonce, List.of()));
      }
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
    return Optional.empty();
  }
}
