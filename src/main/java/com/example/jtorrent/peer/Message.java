package com.example.jtorrent.peer;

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

  private final int type;
  private final byte[] payload;
  private final int offset; // the payload is payload[offset..]: a message can sit in the frame it was read into

  /**
   * Create a message with no payload (CHOKE, UNCHOKE, INTERESTED, NOT_INTERESTED).
   *
   * @param type message type
   */
  public Message(int type) {
    this.type = type;
    this.payload = new byte[0];
    this.offset = 0;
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
  }

  private Message(int type, byte[] payload, int offset, boolean owned) {
    this.type = type;
    this.payload = payload;
    this.offset = offset;
  }

  /**
   * Create a message that takes over the payload array without copying it (the caller must not change it afterwards).
   * Used for messages read off the network, where the array was allocated for this message alone.
   *
   * @param type message type
   * @param payload message payload, owned by the message from now on
   * @return the message
   */
  public static Message adopting(int type, byte[] payload) {
    return new Message(type, payload, 0, true);
  }

  /**
   * Create a message from a frame read off the network (the type byte, then the payload) without copying: the payload is
   * the frame from its second byte on.
   *
   * @param frame the type byte followed by the payload, owned by the message from now on
   * @return the message
   */
  public static Message ofFrame(byte[] frame) {
    return new Message(frame[0] & 0xFF, frame, 1, true);
  }

  /** The number of payload bytes. */
  private int size() {
    return payload.length - offset;
  }

  /**
   * The array that holds the payload, for a reader that wants the bytes without a copy: the payload starts at
   * {@link #payloadOffset()}. The array must not be changed.
   *
   * @return the backing array
   */
  public byte[] payloadArray() {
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
    return new Message(HAVE, buf.array());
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
    ByteBuffer buf = ByteBuffer.allocate(12);
    buf.putInt(index);
    buf.putInt(begin);
    buf.putInt(length);
    return new Message(REQUEST, buf.array());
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
    ByteBuffer buf = ByteBuffer.allocate(8 + block.length);
    buf.putInt(index);
    buf.putInt(begin);
    buf.put(block);
    return new Message(PIECE, buf.array());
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
    return new Message(CANCEL, buf.array());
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
    return new Message(PORT, buf.array());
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
    ByteBuffer buf = ByteBuffer.wrap(payload, offset, size());
    return new int[] {buf.getInt(), buf.getInt()};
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
    System.arraycopy(payload, offset + 8, block, 0, block.length);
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
    if (type == KEEP_ALIVE) {
      return new byte[] {0, 0, 0, 0};
    }

    int length = 1 + size();
    ByteBuffer buf = ByteBuffer.allocate(4 + length);
    buf.putInt(length);
    buf.put((byte) type);
    buf.put(payload, offset, size());
    return buf.array();
  }

  /**
   * Deserialize a message from bytes (without length prefix).
   *
   * @param data message data (type + payload)
   * @return deserialized message
   */
  public static Message deserialize(byte[] data) {
    if (data == null || data.length == 0) {
      return new Message(KEEP_ALIVE);
    }
    int type = data[0] & 0xFF;
    byte[] payload = new byte[data.length - 1];
    if (payload.length > 0) {
      System.arraycopy(data, 1, payload, 0, payload.length);
    }
    return new Message(type, payload);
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
    return type == other.type && Arrays.equals(payload, offset, payload.length, other.payload, other.offset, other.payload.length);
  }

  @Override
  public int hashCode() {
    int result = type;
    result = 31 * result + Arrays.hashCode(Arrays.copyOfRange(payload, offset, payload.length));
    return result;
  }
}
