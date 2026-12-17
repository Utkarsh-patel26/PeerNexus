package com.example.jtorrent.relay;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Time-limited TURN credentials in the form coturn checks with {@code use-auth-secret}: the user name is the time the
 * credential ends (Unix seconds), a colon and a label (here the room), and the password is the Base64 of the HMAC-SHA1
 * of the user name under the secret that the relay and the TURN server share. Nothing is stored: the TURN server
 * recomputes it.
 */
public final class TurnCredentials {

  private static final int MAX_ROOM_CHARS = 64;

  private TurnCredentials() {
  }

  /**
   * One minted credential.
   *
   * @param username {@code <expiry>:<room>}
   * @param credential the password
   */
  public record Minted(String username, String credential) {
  }

  /**
   * Make a credential that works for a while.
   *
   * @param secret the secret shared with the TURN server
   * @param room the room it is for (letters and digits)
   * @param nowSeconds the time now, in Unix seconds
   * @param ttlSeconds how long it works
   * @return the user name and password
   * @throws IllegalArgumentException if the room text is empty, long, or has characters outside letters and digits
   */
  public static Minted mint(String secret, String room, long nowSeconds, int ttlSeconds) {
    if (room == null || room.isEmpty() || room.length() > MAX_ROOM_CHARS || !room.matches("[A-Za-z0-9_-]+")) {
      throw new IllegalArgumentException("Not a room id: " + room);
    }
    String username = (nowSeconds + ttlSeconds) + ":" + room;
    try {
      // The TURN REST scheme (coturn --use-auth-secret) defines HMAC-SHA-1 for these credentials. HMAC does
      // not depend on SHA-1 being collision resistant, so it stays sound. See SECURITY.md.
      Mac mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
      return new Minted(username, Base64.getEncoder().encodeToString(
          mac.doFinal(username.getBytes(StandardCharsets.UTF_8))));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA1 is not available: " + e.getMessage(), e);
    }
  }
}
