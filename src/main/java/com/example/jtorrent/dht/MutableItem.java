package com.example.jtorrent.dht;

import com.example.jtorrent.identity.NodeIdentity;

/**
 * A BEP 44 mutable item: a value that only the holder of a key can change, stored in the DHT under
 * {@code SHA-1(key + salt)}.
 *
 * @param key the publisher's Ed25519 public key (32 bytes)
 * @param salt optional extra bytes that give one key several items (at most 64 bytes)
 * @param value the value (at most 1000 bytes)
 * @param seq the sequence number; a higher one replaces a lower one
 * @param signature the publisher's signature (64 bytes) over salt, seq and value
 */
public record MutableItem(byte[] key, byte[] salt, byte[] value, long seq, byte[] signature) {

  public static final int MAX_VALUE = 1000;
  public static final int MAX_SALT = 64;

  /**
   * The bytes that are signed: {@code 4:salt<len>:<salt>} (only when there is a salt), {@code 3:seqi<seq>e} and
   * {@code 1:v<len>:<value>}.
   *
   * @param salt the salt
   * @param seq the sequence number
   * @param value the value
   * @return the bytes
   */
  public static byte[] signingBytes(byte[] salt, long seq, byte[] value) {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    if (salt.length > 0) {
      out.writeBytes(("4:salt" + salt.length + ":").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
      out.writeBytes(salt);
    }
    out.writeBytes(("3:seqi" + seq + "e1:v" + value.length + ":").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    out.writeBytes(value);
    return out.toByteArray();
  }

  /**
   * Sign a value.
   *
   * @param identity the publisher
   * @param salt the salt
   * @param value the value
   * @param seq the sequence number
   * @return the signed item
   */
  public static MutableItem sign(NodeIdentity identity, byte[] salt, byte[] value, long seq) {
    return new MutableItem(identity.nodeId(), salt.clone(), value.clone(), seq,
        identity.sign(signingBytes(salt, seq, value)));
  }

  /**
   * Where this item lives in the DHT.
   *
   * @return the 20-byte target
   */
  public byte[] target() {
    try {
      // SHA-1 only names the item: BEP 44 defines target = SHA-1(public key + salt). The value itself is
      // protected by an Ed25519 signature, not by this hash. See SECURITY.md.
      java.security.MessageDigest sha1 = java.security.MessageDigest.getInstance("SHA-1");
      sha1.update(key);
      sha1.update(salt);
      return sha1.digest();
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Whether the signature is the key's signature over this item.
   *
   * @return true when it is valid
   */
  public boolean verify() {
    if (key.length != 32 || signature.length != 64 || seq < 0) {
      return false;
    }
    try {
      return NodeIdentity.verify(key, signingBytes(salt, seq, value), signature);
    } catch (RuntimeException e) {
      return false;
    }
  }
}
