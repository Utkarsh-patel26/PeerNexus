package com.example.jtorrent.identity;

import com.example.jtorrent.util.Base32;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import javax.crypto.KeyAgreement;

/** The node's long-term keys: an Ed25519 pair whose public key is the NodeId, and a separate X25519 pair. */
public final class NodeIdentity {

  private static final byte[] ED25519_PREFIX = {0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00};
  private static final byte[] X25519_PREFIX = {0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00};

  private final KeyPair signing;
  private final KeyPair agreement;

  NodeIdentity(KeyPair signing, KeyPair agreement) {
    this.signing = signing;
    this.agreement = agreement;
  }

  KeyPair signingPair() {
    return signing;
  }

  KeyPair agreementPair() {
    return agreement;
  }

  /**
   * The NodeId.
   *
   * @return the raw 32-byte Ed25519 public key
   */
  public byte[] nodeId() {
    return raw(signing.getPublic());
  }

  /**
   * The NodeId as text.
   *
   * @return lower-case base32 (52 characters)
   */
  public String nodeIdText() {
    return Base32.encode(nodeId());
  }

  /**
   * The key for the transport handshake.
   *
   * @return the raw 32-byte X25519 public key
   */
  public byte[] agreementPublicKey() {
    return raw(agreement.getPublic());
  }

  /**
   * Sign a message with the Ed25519 key.
   *
   * @param message the message
   * @return the 64-byte signature
   */
  public byte[] sign(byte[] message) {
    try {
      Signature signature = Signature.getInstance("Ed25519");
      signature.initSign(signing.getPrivate());
      signature.update(message);
      return signature.sign();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Ed25519 signing failed", e);
    }
  }

  /**
   * Verify an Ed25519 signature.
   *
   * @param nodeId raw 32-byte public key
   * @param message the signed message
   * @param signature the signature
   * @return true if the signature is valid for that NodeId; false for any invalid input
   */
  public static boolean verify(byte[] nodeId, byte[] message, byte[] signature) {
    if (nodeId == null || nodeId.length != 32 || signature == null || signature.length != 64) {
      return false;
    }
    try {
      Signature verifier = Signature.getInstance("Ed25519");
      verifier.initVerify(publicKey("Ed25519", ED25519_PREFIX, nodeId));
      verifier.update(message);
      return verifier.verify(signature);
    } catch (GeneralSecurityException e) {
      return false;
    }
  }

  /**
   * The X25519 shared secret with a peer.
   *
   * @param peerAgreementPublicKey the peer's raw 32-byte X25519 public key
   * @return the 32-byte shared secret
   */
  public byte[] agree(byte[] peerAgreementPublicKey) {
    return agree(agreement.getPrivate(), peerAgreementPublicKey);
  }

  static byte[] agree(PrivateKey privateKey, byte[] peerPublic) {
    try {
      KeyAgreement agreement = KeyAgreement.getInstance("X25519");
      agreement.init(privateKey);
      agreement.doPhase(publicKey("X25519", X25519_PREFIX, peerPublic), true);
      return agreement.generateSecret();
    } catch (GeneralSecurityException e) {
      throw new IllegalArgumentException("Not a usable X25519 key", e);
    }
  }

  static byte[] raw(PublicKey key) {
    byte[] encoded = key.getEncoded();
    return Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length);
  }

  static PublicKey signingPublic(byte[] raw) throws GeneralSecurityException {
    return publicKey("Ed25519", ED25519_PREFIX, raw);
  }

  static PublicKey agreementPublic(byte[] raw) throws GeneralSecurityException {
    return publicKey("X25519", X25519_PREFIX, raw);
  }

  private static PublicKey publicKey(String algorithm, byte[] prefix, byte[] raw) throws GeneralSecurityException {
    if (raw.length != 32) {
      throw new java.security.InvalidKeyException("A public key is 32 bytes, not " + raw.length);
    }
    byte[] encoded = Arrays.copyOf(prefix, prefix.length + 32);
    System.arraycopy(raw, 0, encoded, prefix.length, 32);
    return KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(encoded));
  }
}
