package com.example.jtorrent.peer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * BitTorrent peer wire protocol message.
 */
public class Message {

  /** Message type IDs. */
  public static final int CHOKE = 0;
  public static final int UNCHOKE = 1;
  public static final int INTERESTED = 2;
  public static final int NOT_INTERESTED = 3;
  public static final int HAVE = 4;
  public static final int BITFIELD = 5;
  public static final int REQUEST = 6;
  public static final int PIECE = 7;
  public static final int CANCEL = 8;
  public static final int PORT = 9;
  public static final int EXTENDED = 20;
  public static final int KEEP_ALIVE = -1;

  // Outgoing requests and pieces own a complete wire frame. Public accessors still return copies.
  private static final int WIRE_HEADER = 5;
  private final int type;
  private byte[] payload;
  private int offset; // the payload is payload[offset..]: a message can sit in the frame it was read into
  private final boolean pooled; // the frame came from BlockBuffers and goes back there with release()
  private final ByteBuffer direct; // a PIECE frame read into a direct buffer: the type byte, index, begin, block (payload is empty until asked for)
  private final java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean();

  /**
   * Create a message with no payload (CHOKE, UNCHOKE, INTERESTED, NOT_INTERESTED).
   *
   * @param type message type
   */
  public Message(int type) {
    this.type = type;
    this.payload = new byte[0];
    this.offset = 0;
    this.pooled = false;
    this.direct = null;
  }

  /**
   * Create a message with payload.
   *
   * @param type message type
   * @param payload message payload
   */
  public Message(int type, byte[] payload) {
    this.type = type;
    this.payload = payload != null ? payload.clone() : new byte[0];
    this.offset = 0;
    this.pooled = false;
    this.direct = null;
  }

  private Message(int type, byte[] payload, int offset, boolean pooled) {
    this.type = type;
    this.payload = payload;
    this.offset = offset;
    this.pooled = pooled;
    this.direct = null;
  }

  private Message(ByteBuffer frame) {
    this.type = frame.get(0) & 0xFF;
    this.payload = new byte[0];
    this.offset = 0;
    this.pooled = true;
    this.direct = frame;
  }

  /**
   * A direct buffer to read a block frame into (see {@link #ofDirectFrame(ByteBuffer)}).
   *
   * @return a buffer of the length of a 16 KiB block's frame, or null when blocks are not read into direct buffers
   */
  public static ByteBuffer newDirectFrame() {
    return BlockBuffers.acquireDirect();
  }

  /**
   * Like {@link #ofPooledFrame(byte[])} for a frame read into a direct buffer from {@link #newDirectFrame()}: the PIECE
   * message that sits in it, to be written to the file and hashed from there. {@link #release()} gives the buffer back.
   *
   * @param frame the type byte followed by the payload, between position 0 and its limit
   * @return the message
   */
  public static Message ofDirectFrame(ByteBuffer frame) {
    return new Message(frame);
  }

  /** Whether the bytes are in a direct buffer ({@link #pieceBlockBuffer()}) and not in an array. */
  public boolean isDirect() {
    return direct != null;
  }

  /** For a message in a direct buffer: the bytes are copied into an array, for whoever wants the array. */
  private void materialize() {
    if (direct != null && payload.length == 0 && direct.limit() > 1) {
      byte[] copy = new byte[direct.limit() - 1];
      direct.get(1, copy);
      payload = copy;
    }
  }

  /**
   * Create a message from a frame read off the network (the type byte, then the payload) without copying: the payload is
   * the frame from its second byte on.
   *
   * @param frame the type byte followed by the payload, owned by the message from now on
   * @return the message
   */
  public static Message ofFrame(byte[] frame) {
    return new Message(frame[0] & 0xFF, frame, 1, false);
  }

  /**
   * An array to read a frame of the given length into: one that was used before when the length is that of a 16 KiB
   * block. Make the message from it with {@link #ofPooledFrame(byte[])}.
   *
   * @param length the frame length
   * @return an array of that length
   */
  public static byte[] newFrame(int length) {
    return BlockBuffers.acquire(length);
  }

  /**
   * Like {@link #ofFrame(byte[])} for an array from {@link #newFrame(int)}: when the message has been dealt with (the
   * block is on disk), {@link #release()} gives the array back to be used again.
   *
   * @param frame the type byte followed by the payload
   * @return the message
   */
  public static Message ofPooledFrame(byte[] frame) {
    return new Message(frame[0] & 0xFF, frame, 1, BlockBuffers.pooled(frame.length));
  }

  /**
   * Say that nothing will read this message's bytes any more, so the array can be reused. Calling it again, or on a
   * message that was not read into a pooled array, does nothing. After this the bytes must not be read.
   */
  public void release() {
    if (pooled && released.compareAndSet(false, true)) {
      if (direct != null) {
        BlockBuffers.releaseDirect(direct);
      } else {
        BlockBuffers.release(payload);
      }
    }
  }

  /** The number of payload bytes. */
  private int size() {
    return direct != null ? direct.limit() - 1 : payload.length - offset;
  }

  /**
   * The array that holds the payload, for a reader that wants the bytes without a copy: the payload starts at
   * {@link #payloadOffset()}. The array must not be changed.
   *
   * @return the backing array
   */
  public byte[] payloadArray() {
    materialize();
    return payload;
  }

  /**
   * Where the payload starts in {@link #payloadArray()}.
   *
   * @return the offset
   */
  public int payloadOffset() {
    return offset;
  }

  /**
   * Get the message type.
   *
   * @return message type ID
   */
  public int type() {
    return type;
  }

  /**
   * Get the message payload.
   *
   * @return payload bytes
   */
  public byte[] payload() {
    materialize();
    return Arrays.copyOfRange(payload, offset, payload.length);
  }

  /**
   * Get the message type name.
   *
   * @return type name string
   */
  public String typeName() {
    switch (type) {
      case KEEP_ALIVE:
        return "KEEP_ALIVE";
      case CHOKE:
        return "CHOKE";
      case UNCHOKE:
        return "UNCHOKE";
      case INTERESTED:
        return "INTERESTED";
      case NOT_INTERESTED:
        return "NOT_INTERESTED";
      case HAVE:
        return "HAVE";
      case BITFIELD:
        return "BITFIELD";
      case REQUEST:
        return "REQUEST";
      case PIECE:
        return "PIECE";
      case CANCEL:
        return "CANCEL";
      case PORT:
        return "PORT";
      case EXTENDED:
        return "EXTENDED";
      default:
        return "UNKNOWN(" + type + ")";
    }
  }

  /**
   * Create a HAVE message.
   *
   * @param pieceIndex the piece index
   * @return HAVE message
   */
  public static Message have(int pieceIndex) {
    ByteBuffer buf = ByteBuffer.allocate(4);
    buf.putInt(pieceIndex);
    return new Message(HAVE, buf.array(), 0, false);
  }

  /**
   * Create a BITFIELD message.
   *
   * @param bitfield the bitfield bytes
   * @return BITFIELD message
   */
  public static Message bitfield(byte[] bitfield) {
    return new Message(BITFIELD, bitfield);
  }

  /**
   * Create a REQUEST message.
   *
   * @param index piece index
   * @param begin byte offset within piece
   * @param length number of bytes requested
   * @return REQUEST message
   */
  public static Message request(int index, int begin, int length) {
    ByteBuffer frame = ByteBuffer.allocate(WIRE_HEADER + 12);
    frame.putInt(13).put((byte) REQUEST).putInt(index).putInt(begin).putInt(length);
    return new Message(REQUEST, frame.array(), WIRE_HEADER, false);
  }

  /**
   * Create a PIECE message.
   *
   * @param index piece index
   * @param begin byte offset within piece
   * @param block the data block
   * @return PIECE message
   */
  public static Message piece(int index, int begin, byte[] block) {
    ByteBuffer frame = pieceFrame(index, begin, block.length);
    frame.put(block);
    return new Message(PIECE, frame.array(), WIRE_HEADER, false);
  }

  /** Supplies the complete block directly into its outbound frame. */
  @FunctionalInterface
  public interface PieceReader {
    void read(int index, int begin, byte[] destination, int offset, int length) throws IOException;
  }

  /**
   * Create a PIECE message by reading its data into the frame. A failed read produces no message.
   *
   * @param index piece index
   * @param begin byte offset within piece
   * @param length number of block bytes to read
   * @param reader source that fills the supplied span without retaining the array
   * @return PIECE message
   * @throws IOException if the reader cannot supply the complete block
   */
  public static Message piece(int index, int begin, int length, PieceReader reader) throws IOException {
    ByteBuffer frame = pieceFrame(index, begin, length);
    reader.read(index, begin, frame.array(), frame.position(), length);
    return new Message(PIECE, frame.array(), WIRE_HEADER, false);
  }

  private static ByteBuffer pieceFrame(int index, int begin, int length) {
    ByteBuffer frame = ByteBuffer.allocate(WIRE_HEADER + 8 + length);
    return frame.putInt(9 + length).put((byte) PIECE).putInt(index).putInt(begin);
  }

  /**
   * Create a CANCEL message.
   *
   * @param index piece index
   * @param begin byte offset within piece
   * @param length number of bytes
   * @return CANCEL message
   */
  public static Message cancel(int index, int begin, int length) {
    ByteBuffer buf = ByteBuffer.allocate(12);
    buf.putInt(index);
    buf.putInt(begin);
    buf.putInt(length);
    return new Message(CANCEL, buf.array(), 0, false);
  }

  /**
   * Create a PORT message.
   *
   * @param port the DHT port
   * @return PORT message
   */
  public static Message port(int port) {
    ByteBuffer buf = ByteBuffer.allocate(2);
    buf.putShort((short) port);
    return new Message(PORT, buf.array(), 0, false);
  }

  /**
   * Parse a HAVE message to get the piece index.
   *
   * @return piece index
   */
  public int havePieceIndex() {
    if (type != HAVE || size() < 4) {
      throw new IllegalStateException("Not a HAVE message");
    }
    return ByteBuffer.wrap(payload, offset, size()).getInt();
  }

  /**
   * Parse a REQUEST message to get index, begin, length.
   *
   * @return int array [index, begin, length]
   */
  public int[] requestParams() {
    if (type != REQUEST || size() < 12) {
      throw new IllegalStateException("Not a REQUEST message");
    }
    ByteBuffer buf = ByteBuffer.wrap(payload, offset, size());
    return new int[] {buf.getInt(), buf.getInt(), buf.getInt()};
  }

  /**
   * Parse a PIECE message to get index and begin.
   *
   * @return int array [index, begin]
   */
  public int[] pieceParams() {
    if (type != PIECE || size() < 8) {
      throw new IllegalStateException("Not a PIECE message");
    }
    return new int[] {pieceIndex(), pieceBegin()};
  }

  /**
   * The piece a PIECE message belongs to.
   *
   * @return the piece index
   */
  public int pieceIndex() {
    if (type != PIECE || size() < 8) {
      throw new IllegalStateException("Not a PIECE message");
    }
    return direct != null ? direct.getInt(1) : ByteBuffer.wrap(payload, offset, 8).getInt();
  }

  /**
   * Where in the piece the block of a PIECE message starts.
   *
   * @return the byte offset
   */
  public int pieceBegin() {
    if (type != PIECE || size() < 8) {
      throw new IllegalStateException("Not a PIECE message");
    }
    return direct != null ? direct.getInt(5) : ByteBuffer.wrap(payload, offset + 4, 4).getInt();
  }

  /**
   * The number of bytes after the type byte (for a PIECE: 8 and the block).
   *
   * @return the payload size
   */
  public int payloadSize() {
    return size();
  }

  /**
   * The block of a PIECE message read into a direct buffer, as a buffer of its own (position and limit around the block;
   * the buffer is valid until {@link #release()}).
   *
   * @return the block
   */
  public ByteBuffer pieceBlockBuffer() {
    if (direct == null || size() < 8) {
      throw new IllegalStateException("Not a PIECE message in a direct buffer");
    }
    return direct.duplicate().position(9).limit(direct.limit()).slice();
  }

  /**
   * Get the block data from a PIECE message.
   *
   * @return block data
   */
  public byte[] pieceBlock() {
    if (type != PIECE || size() < 8) {
      throw new IllegalStateException("Not a PIECE message");
    }
    byte[] block = new byte[size() - 8];
    if (direct != null) {
      direct.get(9, block);
    } else {
      System.arraycopy(payload, offset + 8, block, 0, block.length);
    }
    return block;
  }

  /**
   * Parse a CANCEL message to get index, begin, length.
   *
   * @return int array [index, begin, length]
   */
  public int[] cancelParams() {
    if (type != CANCEL || size() < 12) {
      throw new IllegalStateException("Not a CANCEL message");
    }
    ByteBuffer buf = ByteBuffer.wrap(payload, offset, size());
    return new int[] {buf.getInt(), buf.getInt(), buf.getInt()};
  }

  /**
   * Parse a PORT message to get the port number.
   *
   * @return port number
   */
  public int portNumber() {
    if (type != PORT || size() < 2) {
      throw new IllegalStateException("Not a PORT message");
    }
    return ByteBuffer.wrap(payload, offset, size()).getShort() & 0xFFFF;
  }

  /**
   * Serialize the message to bytes with 4-byte length prefix.
   *
   * @return serialized message
   */
  public byte[] serialize() {
    return offset == WIRE_HEADER ? payload.clone() : wireBytes();
  }

  /** Read only for the duration of a synchronous send. */
  byte[] wireBytes() {
    if (offset == WIRE_HEADER) {
      return payload;
    }
    if (type == KEEP_ALIVE) {
      return new byte[] {0, 0, 0, 0};
    }

    materialize();
    int length = 1 + size();
    ByteBuffer buf = ByteBuffer.allocate(4 + length);
    buf.putInt(length);
    buf.put((byte) type);
    buf.put(payload, offset, size());
    return buf.array();
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder();
    sb.append(typeName());

    switch (type) {
      case HAVE:
        if (size() >= 4) {
          sb.append("(piece=").append(havePieceIndex()).append(")");
        }
        break;
      case REQUEST:
      case CANCEL:
        if (size() >= 12) {
          int[] params = type == REQUEST ? requestParams() : cancelParams();
          sb.append("(index=").append(params[0]);
          sb.append(", begin=").append(params[1]);
          sb.append(", length=").append(params[2]).append(")");
        }
        break;
      case PIECE:
        if (size() >= 8) {
          int[] params = pieceParams();
          sb.append("(index=").append(params[0]);
          sb.append(", begin=").append(params[1]);
          sb.append(", length=").append(size() - 8).append(")");
        }
        break;
      case BITFIELD:
        sb.append("(").append(size()).append(" bytes)");
        break;
      case PORT:
        if (size() >= 2) {
          sb.append("(").append(portNumber()).append(")");
        }
        break;
      default:
        break;
    }
    return sb.toString();
  }

  @Override
  public boolean equals(Object obj) {
    if (this == obj) {
      return true;
    }
    if (obj == null || getClass() != obj.getClass()) {
      return false;
    }
    Message other = (Message) obj;
    materialize();
    other.materialize();
    return type == other.type && Arrays.equals(payload, offset, payload.length, other.payload, other.offset, other.payload.length);
  }

  @Override
  public int hashCode() {
    materialize();
    int result = type;
    result = 31 * result + Arrays.hashCode(Arrays.copyOfRange(payload, offset, payload.length));
    return result;
  }
}
