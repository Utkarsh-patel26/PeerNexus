package com.example.jtorrent.room;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A short code that stands for an invitation for ten minutes: {@code K7QF-2MXA-7TRC@relay.example}. The first four
 * letters say which sealed invitation the relay should give; the other eight never leave this computer and make the key
 * that opens it, so the relay can neither read the invitation nor join the room.
 */
public final class RoomCode {

  private static final String LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  private static final int ROUNDS = 300_000;
  private static final int TRIES = 5;

  private final String id;
  private final String secret;
  private final URI relay;
  private final String revoke;
  private final long expiresAt;

  private RoomCode(String id, String secret, URI relay, String revoke, long expiresAt) {
    this.id = id;
    this.secret = secret;
    this.relay = relay;
    this.revoke = revoke;
    this.expiresAt = expiresAt;
  }

  /** @return the code to tell someone, with the relay to ask */
  public String text() {
    String address = relay.getHost() + (relay.getPort() < 0 ? "" : ":" + relay.getPort());
    return id + "-" + secret.substring(0, 4) + "-" + secret.substring(4) + "@" + address;
  }

  /** @return when it stops working, in milliseconds since 1970 */
  public long expiresAt() {
    return expiresAt;
  }

  /**
   * Whether a text looks like a code and not like a link.
   *
   * @param text what somebody typed
   * @return true for a code, with or without a relay
   */
  public static boolean looksLike(String text) {
    return text != null && text.strip().toUpperCase(Locale.ROOT)
        .matches("[A-Z2-7]{4}[- ]?[A-Z2-7]{4}[- ]?[A-Z2-7]{4}(@\\S+)?");
  }

  /**
   * Make a code for an invitation and leave the sealed invitation at its relay.
   *
   * @param link the invitation
   * @return the code
   * @throws RoomException if the relay cannot be reached or has no codes
   */
  static RoomCode publish(RoomLink link) {
    URI relay = link.relays().get(0);
    SecureRandom random = new SecureRandom();
    for (int i = 0; i < TRIES; i++) {
      String id = letters(random, 4);
      String secret = letters(random, 8);
      String revoke = letters(random, 32);
      Keys keys = Keys.of(id, secret);
      HttpResponse<String> answer = ask(relay, "/code/put/" + id + "/" + sha256(keys.proof) + "/" + sha256(revoke) + "/"
          + keys.seal(link.peerNexus()));
      if (answer.statusCode() == 409) {
        continue; // somebody else has these letters right now
      }
      if (answer.statusCode() == 429) {
        throw new RoomException("The relay has made many codes for you; wait a minute, or send the full invite");
      }
      if (answer.statusCode() != 200) {
        throw new RoomException("This relay does not offer room codes; send the full invite instead");
      }
      long seconds;
      try {
        seconds = Long.parseLong(answer.body().strip());
      } catch (NumberFormatException e) {
        throw new RoomException("This relay does not offer room codes; send the full invite instead", e);
      }
      return new RoomCode(id, secret, relay, revoke, System.currentTimeMillis() + seconds * 1000);
    }
    throw new RoomException("The relay is busy; try again, or send the full invite");
  }

  /** Make the code useless right away. Without the relay it still ends by itself. */
  void end() {
    try {
      ask(relay, "/code/end/" + id + "/" + revoke);
    } catch (RoomException e) {
      Logs.LOG.debug("A room code could not be ended: %s", e.getMessage());
    }
  }

  /**
   * Get the invitation a code stands for.
   *
   * @param text the code as typed
   * @param own the relay to ask when the code names none, or null
   * @return the invitation
   * @throws RoomException if the code is wrong, over or cannot be looked up
   */
  static RoomLink redeem(String text, URI own) {
    if (!looksLike(text)) {
      throw new RoomException("That is not a room code");
    }
    String clean = text.strip();
    int at = clean.indexOf('@');
    URI relay = at < 0 ? own : relayOf(clean.substring(at + 1));
    if (relay == null) {
      throw new RoomException("Add the relay to the code, as in K7QF-2MXA-7TRC@relay.example, or ask for the full invite");
    }
    String letters = (at < 0 ? clean : clean.substring(0, at)).replaceAll("[- ]", "").toUpperCase(Locale.ROOT);
    String id = letters.substring(0, 4);
    Keys keys = Keys.of(id, letters.substring(4));
    HttpResponse<String> answer = ask(relay, "/code/get/" + id + "/" + keys.proof);
    if (answer.statusCode() == 429) {
      throw new RoomException("Too many tries; wait a minute");
    }
    if (answer.statusCode() != 200) {
      throw new RoomException("That code does not work: check the letters, or ask for a new one (codes last 10 minutes)");
    }
    try {
      return RoomLink.parse(keys.open(answer.body().strip()));
    } catch (GeneralSecurityException | IllegalArgumentException | RoomLinkException e) {
      throw new RoomException("The relay answered with something that is not an invitation", e);
    }
  }

  private static URI relayOf(String address) {
    try {
      URI uri = URI.create("https://" + address);
      if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
          || !uri.getRawPath().isEmpty() && !uri.getRawPath().equals("/")) {
        throw new IllegalArgumentException();
      }
      // a computer on the same network has no certificate; the invitation is sealed either way
      boolean here = PartyConnection.onThisNetwork(uri.getHost());
      return URI.create((here ? "http://" : "https://") + uri.getHost()
          + (uri.getPort() < 0 ? "" : ":" + uri.getPort()));
    } catch (IllegalArgumentException e) {
      throw new RoomException("The part after @ is not the address of a relay", e);
    }
  }

  private static HttpResponse<String> ask(URI relay, String path) {
    HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).version(HttpClient.Version.HTTP_1_1)
        .build();
    try {
      return http.send(HttpRequest.newBuilder(URI.create(relay.toString().replaceAll("/+$", "") + path))
          .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new RoomException("The relay for the code cannot be reached; check your connection, or use the full invite", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new RoomException("Interrupted while asking the relay");
    }
  }

  private static String letters(SecureRandom random, int count) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < count; i++) {
      out.append(LETTERS.charAt(random.nextInt(LETTERS.length())));
    }
    return out.toString();
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final class Logs {
    static final com.example.jtorrent.logging.Logger LOG = com.example.jtorrent.logging.Logger.getLogger("room");
  }

  /** What the secret letters become: a proof for the relay and a key for the invitation, neither leading to the other. */
  private record Keys(String proof, SecretKeySpec key, byte[] about) {

    static Keys of(String id, String secret) {
      byte[] salt = ("peernexus-room-code-1:" + id).getBytes(StandardCharsets.US_ASCII);
      try {
        byte[] made = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(new PBEKeySpec(secret.toCharArray(), salt, ROUNDS, 512)).getEncoded();
        return new Keys(HexFormat.of().formatHex(made, 0, 32), new SecretKeySpec(made, 32, 32, "AES"), salt);
      } catch (GeneralSecurityException e) {
        throw new IllegalStateException("PBKDF2 is part of Java", e);
      }
    }

    String seal(String text) {
      try {
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(about);
        byte[] sealed = cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
        byte[] all = Arrays.copyOf(nonce, nonce.length + sealed.length);
        System.arraycopy(sealed, 0, all, nonce.length, sealed.length);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(all);
      } catch (GeneralSecurityException e) {
        throw new IllegalStateException("AES-GCM is part of Java", e);
      }
    }

    String open(String sealed) throws GeneralSecurityException {
      byte[] all = Base64.getUrlDecoder().decode(sealed);
      if (all.length < 28) {
        throw new GeneralSecurityException("too short");
      }
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, all, 0, 12));
      cipher.updateAAD(about);
      return new String(cipher.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    }
  }
}
