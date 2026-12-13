package com.example.jtorrent.noise;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.XECPrivateKey;
import java.security.interfaces.XECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.security.spec.XECPublicKeySpec;
import javax.crypto.KeyAgreement;

/** X25519 (RFC 7748) on raw 32-byte keys, through the JCA. */
public final class X25519 {

  /** The length of a key and of a shared secret. */
  public static final int LENGTH = 32;

  private X25519() {
  }

  /** A key pair as raw bytes. */
  public record Pair(byte[] privateKey, byte[] publicKey) {
  }

  /**
   * A fresh random key pair.
   *
   * @param random the randomness
   * @return the pair
   */
  public static Pair generate(SecureRandom random) {
    byte[] secret = new byte[LENGTH];
    random.nextBytes(secret);
    return fromPrivate(secret);
  }

  /**
   * The key pair whose private key is these bytes.
   *
   * @param privateKey 32 bytes (clamped by X25519 itself)
   * @return the pair
   */
  public static Pair fromPrivate(byte[] privateKey) {
    if (privateKey.length != LENGTH) {
      throw new IllegalArgumentException("An X25519 private key is 32 bytes");
    }
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("X25519");
      generator.initialize(NamedParameterSpec.X25519, new FixedBytes(privateKey));
      KeyPair pair = generator.generateKeyPair();
      byte[] scalar = ((XECPrivateKey) pair.getPrivate()).getScalar().orElseThrow();
      return new Pair(scalar, raw(((XECPublicKey) pair.getPublic()).getU()));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("X25519 is not available in this Java runtime", e);
    }
  }

  /**
   * The Diffie-Hellman shared secret.
   *
   * @param privateKey our 32-byte private key
   * @param publicKey their 32-byte public key
   * @return 32 bytes
   * @throws GeneralSecurityException if the public key is malformed or of small order (an all-zero result)
   */
  public static byte[] dh(byte[] privateKey, byte[] publicKey) throws GeneralSecurityException {
    if (publicKey.length != LENGTH) {
      throw new java.security.InvalidKeyException("An X25519 public key is 32 bytes");
    }
    KeyFactory factory = KeyFactory.getInstance("X25519");
    KeyAgreement agreement = KeyAgreement.getInstance("X25519");
    agreement.init(factory.generatePrivate(new java.security.spec.XECPrivateKeySpec(NamedParameterSpec.X25519,
        privateKey)));
    agreement.doPhase(factory.generatePublic(new XECPublicKeySpec(NamedParameterSpec.X25519, u(publicKey))), true);
    byte[] secret = agreement.generateSecret();
    int bits = 0;
    for (byte b : secret) {
      bits |= b;
    }
    if (bits == 0) {
      throw new java.security.InvalidKeyException("The peer's key is of small order");
    }
    return secret;
  }

  /** Little-endian bytes to the u coordinate (the top bit is ignored, as RFC 7748 says). */
  static BigInteger u(byte[] raw) {
    byte[] bigEndian = new byte[LENGTH];
    for (int i = 0; i < LENGTH; i++) {
      bigEndian[i] = raw[LENGTH - 1 - i];
    }
    bigEndian[0] &= 0x7f;
    return new BigInteger(1, bigEndian);
  }

  /** The u coordinate to 32 little-endian bytes. */
  static byte[] raw(BigInteger u) {
    byte[] bigEndian = u.toByteArray();
    byte[] out = new byte[LENGTH];
    for (int i = 0; i < Math.min(LENGTH, bigEndian.length); i++) {
      out[i] = bigEndian[bigEndian.length - 1 - i];
    }
    return out;
  }

  /** Hands the key generator exactly the given bytes. */
  private static final class FixedBytes extends SecureRandom {
    private static final long serialVersionUID = 1L;
    private final byte[] bytes;

    FixedBytes(byte[] bytes) {
      this.bytes = bytes.clone();
    }

    @Override
    public void nextBytes(byte[] out) {
      System.arraycopy(bytes, 0, out, 0, Math.min(out.length, bytes.length));
    }
  }
}
