package com.example.jtorrent.utp;

import java.util.Arrays;
import java.util.Optional;

/**
 * One uTP packet (BEP 29): the 20-byte header, an optional selective-ACK extension and the payload.
 *
 * <pre>
 * 0       4       8               16              24              32
 * +-------+-------+---------------+---------------+---------------+
 * | type  | ver   | extension     | connection_id                 |
 * +-------+-------+---------------+---------------+---------------+
 * | timestamp_microseconds                                        |
 * +---------------+---------------+---------------+---------------+
 * | timestamp_difference_microseconds                             |
 * +---------------+---------------+---------------+---------------+
 * | wnd_size                                                      |
 * +---------------+---------------+---------------+---------------+
 * | seq_nr                        | ack_nr                        |
 * +---------------+---------------+---------------+---------------+
 * </pre>
 *
 * @param type ST_DATA, ST_FIN, ST_STATE, ST_RESET or ST_SYN
 * @param connectionId the connection id (16 bits)
 * @param timestampMicros the sender's clock when sending (32 bits)
 * @param timestampDiffMicros the delay the sender last measured on packets it received (32 bits)
 * @param windowSize bytes the sender can still receive
 * @param seqNr this packet's sequence number (16 bits)
 * @param ackNr the last sequence number received in order (16 bits)
 * @param selectiveAck the selective-ACK bitmask (first bit is ack_nr + 2), or null
 * @param payload the data, empty for anything but ST_DATA
 */
public record UtpPacket(int type, int connectionId, long timestampMicros, long timestampDiffMicros, long windowSize,
    int seqNr, int ackNr, byte[] selectiveAck, byte[] payload) {

  /** Data. */
  public static final int ST_DATA = 0;
  /** Finish: the sender has no more data. */
  public static final int ST_FIN = 1;
  /** An acknowledgement without data. */
  public static final int ST_STATE = 2;
  /** The connection is gone. */
  public static final int ST_RESET = 3;
  /** Opens a connection. */
  public static final int ST_SYN = 4;
  /** The protocol version this implements. */
  public static final int VERSION = 1;
  /** Header size without extensions. */
  public static final int HEADER_SIZE = 20;
  /** Extension type of the selective ACK. */
  static final int EXTENSION_SELECTIVE_ACK = 1;
  /** Most extensions a packet may chain before it is refused. */
  private static final int MAX_EXTENSIONS = 8;

  /**
   * Build a packet.
   */
  public UtpPacket {
    if (type < ST_DATA || type > ST_SYN) {
      throw new IllegalArgumentException("Unknown uTP packet type " + type);
    }
    if (selectiveAck != null && (selectiveAck.length < 4 || selectiveAck.length % 4 != 0
        || selectiveAck.length > 255)) {
      throw new IllegalArgumentException("A selective ACK is a multiple of 4 bytes");
    }
    payload = payload == null ? new byte[0] : payload;
  }

  /**
   * Whether a datagram looks like uTP rather than a DHT message: version 1 and a known type in the first byte, which
   * a bencoded DHT message (it starts with 'd') never has.
   *
   * @param data the datagram
   * @param length its length
   * @return true for something to hand to uTP
   */
  public static boolean looksLikeUtp(byte[] data, int length) {
    if (length < HEADER_SIZE) {
      return false;
    }
    int type = (data[0] & 0xff) >>> 4;
    return (data[0] & 0x0f) == VERSION && type <= ST_SYN;
  }

  /**
   * Encode the packet.
   *
   * @return the datagram
   */
  public byte[] encode() {
    int extensionBytes = selectiveAck == null ? 0 : 2 + selectiveAck.length;
    byte[] out = new byte[HEADER_SIZE + extensionBytes + payload.length];
    out[0] = (byte) (type << 4 | VERSION);
    out[1] = (byte) (selectiveAck == null ? 0 : EXTENSION_SELECTIVE_ACK);
    putShort(out, 2, connectionId);
    putInt(out, 4, timestampMicros);
    putInt(out, 8, timestampDiffMicros);
    putInt(out, 12, windowSize);
    putShort(out, 16, seqNr);
    putShort(out, 18, ackNr);
    int at = HEADER_SIZE;
    if (selectiveAck != null) {
      out[at] = 0; // no further extension
      out[at + 1] = (byte) selectiveAck.length;
      System.arraycopy(selectiveAck, 0, out, at + 2, selectiveAck.length);
      at += 2 + selectiveAck.length;
    }
    System.arraycopy(payload, 0, out, at, payload.length);
    return out;
  }

  /**
   * Parse a datagram; anything malformed is refused (the bytes come from the network).
   *
   * @param data the datagram
   * @param length its length
   * @return the packet, or empty when it is not a valid uTP packet
   */
  public static Optional<UtpPacket> parse(byte[] data, int length) {
    if (!looksLikeUtp(data, length)) {
      return Optional.empty();
    }
    int type = (data[0] & 0xff) >>> 4;
    int extension = data[1] & 0xff;
    int at = HEADER_SIZE;
    byte[] selectiveAck = null;
    int count = 0;
    while (extension != 0) {
      if (++count > MAX_EXTENSIONS || at + 2 > length) {
        return Optional.empty();
      }
      int next = data[at] & 0xff;
      int extLength = data[at + 1] & 0xff;
      if (at + 2 + extLength > length) {
        return Optional.empty();
      }
      if (extension == EXTENSION_SELECTIVE_ACK) {
        if (extLength < 4 || extLength % 4 != 0) {
          return Optional.empty();
        }
        selectiveAck = Arrays.copyOfRange(data, at + 2, at + 2 + extLength);
      }
      at += 2 + extLength;
      extension = next;
    }
    return Optional.of(new UtpPacket(type, getShort(data, 2), getInt(data, 4), getInt(data, 8), getInt(data, 12),
        getShort(data, 16), getShort(data, 18), selectiveAck, Arrays.copyOfRange(data, at, length)));
  }

  /**
   * Whether the selective ACK says this sequence number arrived.
   *
   * @param seq a sequence number after ack_nr + 1
   * @return true if its bit is set
   */
  public boolean selectivelyAcked(int seq) {
    if (selectiveAck == null) {
      return false;
    }
    int bit = (seq - ackNr - 2) & 0xffff;
    if (bit >= selectiveAck.length * 8) {
      return false;
    }
    return (selectiveAck[bit >> 3] & (1 << (bit & 7))) != 0;
  }

  private static void putShort(byte[] out, int at, int value) {
    out[at] = (byte) (value >>> 8);
    out[at + 1] = (byte) value;
  }

  private static void putInt(byte[] out, int at, long value) {
    out[at] = (byte) (value >>> 24);
    out[at + 1] = (byte) (value >>> 16);
    out[at + 2] = (byte) (value >>> 8);
    out[at + 3] = (byte) value;
  }

  private static int getShort(byte[] in, int at) {
    return (in[at] & 0xff) << 8 | in[at + 1] & 0xff;
  }

  private static long getInt(byte[] in, int at) {
    return ((long) (in[at] & 0xff) << 24 | (in[at + 1] & 0xff) << 16 | (in[at + 2] & 0xff) << 8 | in[at + 3] & 0xff)
        & 0xffffffffL;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof UtpPacket p && type == p.type && connectionId == p.connectionId
        && timestampMicros == p.timestampMicros && timestampDiffMicros == p.timestampDiffMicros
        && windowSize == p.windowSize && seqNr == p.seqNr && ackNr == p.ackNr
        && Arrays.equals(selectiveAck, p.selectiveAck) && Arrays.equals(payload, p.payload);
  }

  @Override
  public int hashCode() {
    return java.util.Objects.hash(type, connectionId, seqNr, ackNr) * 31 + Arrays.hashCode(payload);
  }

  @Override
  public String toString() {
    return "UtpPacket[type=" + type + ", id=" + connectionId + ", seq=" + seqNr + ", ack=" + ackNr + ", wnd="
        + windowSize + ", payload=" + payload.length + (selectiveAck == null ? "" : ", sack") + "]";
  }
}
