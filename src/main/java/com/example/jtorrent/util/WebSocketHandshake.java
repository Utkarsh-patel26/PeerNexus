package com.example.jtorrent.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** The one computation both ends of a WebSocket's opening handshake make (RFC 6455, section 4.2.2). */
public final class WebSocketHandshake {

  private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

  private WebSocketHandshake() {
  }

  /**
   * The answer to a client's key.
   *
   * @param key the client's {@code Sec-WebSocket-Key}
   * @return the {@code Sec-WebSocket-Accept} value
   */
  public static String accept(String key) {
    try {
      // RFC 6455 fixes SHA-1 for the accept key; it is not a security measure.
      return Base64.getEncoder().encodeToString(
          MessageDigest.getInstance("SHA-1").digest((key + GUID).getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
