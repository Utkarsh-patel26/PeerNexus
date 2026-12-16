package com.example.jtorrent.relay;

import com.example.jtorrent.util.Json;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Access tokens for a self-hosted LiveKit server: a JWT signed (HS256) with the secret of an API key that the relay
 * and the LiveKit server share. A token lets one identity join one room, to publish and to subscribe, for a while; it
 * carries no admin rights.
 */
public final class LiveKitTokens {

  private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();

  private LiveKitTokens() {
  }

  /**
   * Make a token.
   *
   * @param key the API key's name (the issuer)
   * @param secret the API key's secret
   * @param room the LiveKit room (the PeerNexus room id)
   * @param identity who joins (the node id)
   * @param nowSeconds the time now, in Unix seconds
   * @param ttlSeconds how long the token can be used to join
   * @return the signed token
   * @throws IllegalArgumentException if the room or the identity is empty, long or has characters outside letters,
   *     digits, underscore and hyphen
   */
  public static String mint(String key, String secret, String room, String identity, long nowSeconds, int ttlSeconds) {
    check(room, "room");
    check(identity, "identity");
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "HS256");
    header.put("typ", "JWT");
    Map<String, Object> video = new LinkedHashMap<>();
    video.put("room", room);
    video.put("roomJoin", true);
    video.put("canPublish", true);
    video.put("canSubscribe", true);
    video.put("canPublishData", true);
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", key);
    claims.put("sub", identity);
    claims.put("nbf", nowSeconds - 10);
    claims.put("exp", nowSeconds + ttlSeconds);
    claims.put("video", video);
    String signingInput = URL.encodeToString(Json.write(header).getBytes(StandardCharsets.UTF_8)) + "."
        + URL.encodeToString(Json.write(claims).getBytes(StandardCharsets.UTF_8));
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return signingInput + "." + URL.encodeToString(mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA256 is not available: " + e.getMessage(), e);
    }
  }

  private static void check(String value, String what) {
    if (value == null || value.isEmpty() || value.length() > 64 || !value.matches("[A-Za-z0-9_-]+")) {
      throw new IllegalArgumentException("Not a " + what + ": " + value);
    }
  }
}
