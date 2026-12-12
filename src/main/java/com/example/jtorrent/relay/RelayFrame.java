package com.example.jtorrent.relay;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/** One message between a node and a relay: a type and a payload, length-prefixed on a byte stream. */
public record RelayFrame(int type, byte[] payload) {

  public static final int HELLO = 1;
  public static final int CHALLENGE = 2;
  public static final int AUTH = 3;
  public static final int WELCOME = 4;
  public static final int ERROR = 5;
  public static final int CONNECT = 6;
  public static final int INCOMING = 7;
  public static final int ACCEPT = 8;
  public static final int REJECT = 9;
  public static final int SESSION = 10;
  public static final int DATA = 11;
  public static final int CLOSE = 12;
  public static final int PING = 13;
  public static final int PONG = 14;
  public static final int SHUTDOWN = 15;

  public static final int VERSION = 1;
  /** The largest frame (type and payload) either side accepts; anything bigger ends the connection. */
  public static final int MAX_FRAME = 70_000;

  public static final int ERR_BAD_FRAME = 1;
  public static final int ERR_AUTH = 2;
  public static final int ERR_RATE_LIMITED = 3;
  public static final int ERR_UNAVAILABLE = 4;
  public static final int ERR_LIMIT = 5;
  public static final int ERR_SESSION_CLOSED = 6;
  public static final int ERR_IDLE = 7;

  /**
   * An error frame.
   *
   * @param code one of the ERR_ codes
   * @param message short text, never a hash or a file name
   * @return the frame
   */
  public static RelayFrame error(int code, String message) {
    return error(code, 0, message);
  }

  /**
   * An error frame that answers one request.
   *
   * @param code one of the ERR_ codes
   * @param requestId the request it answers, zero if it answers none
   * @param message short text, never a hash or a file name
   * @return the frame
   */
  public static RelayFrame error(int code, long requestId, String message) {
    byte[] text = message.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    return new RelayFrame(ERROR, ByteBuffer.allocate(9 + text.length).put((byte) code).putLong(requestId).put(text)
        .array());
  }

  /**
   * The request id of an error frame.
   *
   * @return the id, zero if none
   */
  public long errorRequestId() {
    return payload.length >= 9 ? ByteBuffer.wrap(payload, 1, 8).getLong() : 0;
  }

  /**
   * The text of an error frame.
   *
   * @return the message
   */
  public String errorMessage() {
    return payload.length > 9 ? new String(payload, 9, payload.length - 9, java.nio.charset.StandardCharsets.UTF_8)
        : "";
  }

  /**
   * A frame whose payload starts with a session id.
   *
   * @param type frame type
   * @param sessionId the session
   * @param rest the bytes after the id
   * @return the frame
   */
  public static RelayFrame forSession(int type, long sessionId, byte[] rest) {
    return new RelayFrame(type, ByteBuffer.allocate(8 + rest.length).putLong(sessionId).put(rest).array());
  }

  public long sessionId() {
    if (payload.length < 8) {
      throw new IllegalArgumentException("A session frame needs 8 bytes of session id");
    }
    return ByteBuffer.wrap(payload).getLong();
  }

  /**
   * The bytes after the 8-byte session id.
   *
   * @return the rest of the payload
   */
  public byte[] afterSessionId() {
    return java.util.Arrays.copyOfRange(payload, 8, payload.length);
  }

  /**
   * Write the frame: 4 bytes of length (type and payload), the type, the payload.
   *
   * @param out where to write
   * @throws IOException if the stream fails
   */
  public void writeTo(OutputStream out) throws IOException {
    byte[] bytes = ByteBuffer.allocate(5 + payload.length).putInt(1 + payload.length).put((byte) type).put(payload)
        .array();
    out.write(bytes);
    out.flush();
  }

  /**
   * Read one frame, refusing any whose declared length is empty or above {@link #MAX_FRAME} before reading its body.
   *
   * @param in the stream
   * @return the frame
   * @throws IOException on a stream failure, end of stream or a bad length
   */
  public static RelayFrame readFrom(DataInputStream in) throws IOException {
    int length;
    try {
      length = in.readInt();
    } catch (EOFException e) {
      throw new EOFException("The connection ended");
    }
    if (length < 1 || length > MAX_FRAME) {
      throw new IOException("A frame of " + length + " bytes is not allowed");
    }
    byte[] body = new byte[length];
    in.readFully(body);
    return new RelayFrame(body[0] & 0xFF, java.util.Arrays.copyOfRange(body, 1, body.length));
  }
}
