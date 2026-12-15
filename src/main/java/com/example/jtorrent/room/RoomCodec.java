package com.example.jtorrent.room;

import com.example.jtorrent.identity.NodeIdentity;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * What a message in a room looks like on the wire: a sender's NodeId, a counter that only goes up, and the message
 * sealed with the room key (AES-256-GCM, with the room, the sender and the counter as associated data). Inside the seal
 * is the type, the sender's Ed25519 signature over everything that matters, and the body. Members, not only the host,
 * can therefore tell who wrote a message, and a host that forwards it cannot change it.
 */
final class RoomCodec {

  static final int NONCE = 12;
  static final int TAG_BITS = 128;
  static final int SIGNATURE = 64;
  /** The size of everything an envelope adds to its body: sender, counter, nonce, type, signature, GCM tag. */
  static final int OVERHEAD = 32 + 8 + NONCE + 1 + SIGNATURE + TAG_BITS / 8;

  /** An opened message. */
  record Opened(byte[] sender, long counter, int type, byte[] body) {
  }

  private final SecureRandom random = new SecureRandom();
  private final byte[] roomId;
  private final SecretKeySpec key;

  RoomCodec(byte[] roomId, byte[] roomKey) {
    this.roomId = roomId.clone();
    this.key = new SecretKeySpec(roomKey, "AES");
  }

  byte[] seal(NodeIdentity me, long counter, int type, byte[] body) {
    byte[] sender = me.nodeId();
    byte[] signature = me.sign(signedPart(sender, counter, type, body));
    ByteBuffer plain = ByteBuffer.allocate(1 + SIGNATURE + body.length);
    plain.put((byte) type).put(signature).put(body);
    byte[] nonce = new byte[NONCE];
    random.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(associated(sender, counter));
      byte[] sealed = cipher.doFinal(plain.array());
      ByteBuffer out = ByteBuffer.allocate(32 + 8 + NONCE + sealed.length);
      out.put(sender).putLong(counter).put(nonce).put(sealed);
      return out.array();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("The message could not be sealed", e);
    }
  }

  /**
   * Open a message.
   *
   * @param envelope the bytes from the wire
   * @return the message, or null if it was not sealed with this room's key or its signature is not the sender's
   */
  Opened open(byte[] envelope) {
    if (envelope.length < OVERHEAD) {
      return null;
    }
    ByteBuffer in = ByteBuffer.wrap(envelope);
    byte[] sender = new byte[32];
    in.get(sender);
    long counter = in.getLong();
    byte[] nonce = new byte[NONCE];
    in.get(nonce);
    byte[] sealed = new byte[in.remaining()];
    in.get(sealed);
    byte[] plain;
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(associated(sender, counter));
      plain = cipher.doFinal(sealed);
    } catch (GeneralSecurityException e) {
      return null;
    }
    if (plain.length < 1 + SIGNATURE) {
      return null;
    }
    int type = plain[0] & 0xff;
    byte[] signature = Arrays.copyOfRange(plain, 1, 1 + SIGNATURE);
    byte[] body = Arrays.copyOfRange(plain, 1 + SIGNATURE, plain.length);
    if (!NodeIdentity.verify(sender, signedPart(sender, counter, type, body), signature)) {
      return null;
    }
    return new Opened(sender, counter, type, body);
  }

  private byte[] associated(byte[] sender, long counter) {
    return ByteBuffer.allocate(roomId.length + 32 + 8).put(roomId).put(sender).putLong(counter).array();
  }

  private byte[] signedPart(byte[] sender, long counter, int type, byte[] body) {
    byte[] label = "peernexus-room-message".getBytes(StandardCharsets.US_ASCII);
    return ByteBuffer.allocate(label.length + roomId.length + 32 + 8 + 1 + body.length).put(label).put(roomId)
        .put(sender).putLong(counter).put((byte) type).put(body).array();
  }
}
