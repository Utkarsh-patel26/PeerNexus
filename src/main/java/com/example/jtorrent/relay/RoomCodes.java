package com.example.jtorrent.relay;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Short-lived room codes. The relay keeps an invitation that it cannot read (it is sealed with a key made from the part
 * of the code the relay never sees) under the first letters of the code, for ten minutes. Asking takes a proof made from
 * the secret part; a few wrong proofs end the code.
 */
final class RoomCodes {

  static final long TTL_MILLIS = 10 * 60_000;
  static final int MAX_WRONG = 8;
  private static final int MAX_CODES = 2_000;
  private static final int MAX_SEALED = 3_000;

  private record Code(String proofHash, String revokeHash, String sealed, long expiresAt) {
  }

  private final LongSupplier millis;
  private final RateLimiter stores;
  private final RateLimiter asks;
  private final Map<String, Code> codes = new HashMap<>();
  private final Map<String, Integer> wrong = new HashMap<>();

  RoomCodes(int perIpPerMinute, LongSupplier millis) {
    this.millis = millis;
    this.stores = new RateLimiter(perIpPerMinute, 60_000, millis);
    this.asks = new RateLimiter(perIpPerMinute * 2, 60_000, millis);
  }

  /** What became of a request: an HTTP status and a text. */
  record Result(int status, String text) {
  }

  /**
   * Answer a request.
   *
   * @param path {@code /code/put/<id>/<proof hash>/<revoke hash>/<sealed>}, {@code /code/get/<id>/<proof>} or
   *     {@code /code/end/<id>/<revoke secret>}
   * @param from who asks (an address)
   * @return the answer
   */
  Result handle(String path, String from) {
    String[] parts = path.substring("/code/".length()).split("/", -1);
    if (parts.length == 5 && parts[0].equals("put")) {
      return put(parts[1], parts[2], parts[3], parts[4], from);
    }
    if (parts.length == 3 && parts[0].equals("get")) {
      if (!asks.tryAcquire(from)) {
        return new Result(429, "too many tries, wait a minute\n");
      }
      return get(parts[1], parts[2]).map(sealed -> new Result(200, sealed))
          .orElse(new Result(404, "no such code\n"));
    }
    if (parts.length == 3 && parts[0].equals("end")) {
      return new Result(end(parts[1], parts[2]) ? 200 : 404, "\n");
    }
    return new Result(400, "not a request for a code\n");
  }

  private synchronized Result put(String id, String proofHash, String revokeHash, String sealed, String from) {
    if (!id.matches("[A-Z2-7]{4}") || !proofHash.matches("[0-9a-f]{64}") || !revokeHash.matches("[0-9a-f]{64}")
        || sealed.length() > MAX_SEALED || !sealed.matches("[A-Za-z0-9_-]{16,}")) {
      return new Result(400, "not a code\n");
    }
    if (!stores.tryAcquire(from)) {
      return new Result(429, "too many codes, wait a minute\n");
    }
    long now = millis.getAsLong();
    codes.entrySet().removeIf(entry -> entry.getValue().expiresAt <= now);
    wrong.keySet().retainAll(codes.keySet());
    if (codes.containsKey(id)) {
      return new Result(409, "taken\n");
    }
    if (codes.size() >= MAX_CODES) {
      return new Result(503, "too many codes, try again later\n");
    }
    codes.put(id, new Code(proofHash, revokeHash, sealed, now + TTL_MILLIS));
    return new Result(200, String.valueOf(TTL_MILLIS / 1000));
  }

  /** Every failure looks the same: unknown, expired, ended and wrong. */
  private synchronized Optional<String> get(String id, String proof) {
    Code code = codes.get(id);
    if (code == null || code.expiresAt <= millis.getAsLong()) {
      codes.remove(id);
      wrong.remove(id);
      return Optional.empty();
    }
    if (!same(code.proofHash, proof)) {
      if (wrong.merge(id, 1, Integer::sum) >= MAX_WRONG) {
        codes.remove(id);
        wrong.remove(id);
      }
      return Optional.empty();
    }
    return Optional.of(code.sealed);
  }

  private synchronized boolean end(String id, String secret) {
    Code code = codes.get(id);
    if (code == null || !same(code.revokeHash, secret)) {
      return false;
    }
    codes.remove(id);
    wrong.remove(id);
    return true;
  }

  private static boolean same(String hash, String secret) {
    return MessageDigest.isEqual(hash.getBytes(StandardCharsets.US_ASCII),
        hash(secret).getBytes(StandardCharsets.US_ASCII));
  }

  static String hash(String secret) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(secret.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
