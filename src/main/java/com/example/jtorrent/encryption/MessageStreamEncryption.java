package com.example.jtorrent.encryption;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * The cryptographic primitives of Message Stream Encryption (MSE, also called Protocol Encryption or PE; the
 * specification is the "Message Stream Encryption" document of the libtorrent/Vuze/BitComet authors, and it has no BEP
 * number): a 768-bit Diffie-Hellman exchange and RC4 keyed from the shared secret with the first 1024 bytes of
 * keystream discarded. {@link MseHandshake} runs the protocol on top of this class.
 */
public class MessageStreamEncryption {

  /** The 768-bit safe prime of the specification. */
  public static final BigInteger DH_P = new BigInteger(
      "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74"
          + "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437"
          + "4FE1356D6D51C245E485B576625E7EC6F44C42E9A63A36210000000000090563",
      16);

  /** The generator. */
  public static final BigInteger DH_G = BigInteger.valueOf(2);

  /** Length in bytes of public keys and of the shared secret. */
  public static final int KEY_BYTES = 96;

  /** Bytes of RC4 keystream thrown away before use. */
  public static final int RC4_DISCARD = 1024;

  private final SecureRandom random = new SecureRandom();
  private BigInteger privateKey;
  private BigInteger publicKey;
  private byte[] secret;
  private Rc4 sendCipher;
  private Rc4 receiveCipher;

  /** The values of the crypto_provide and crypto_select fields. */
  public enum CryptoMode {
    PLAINTEXT(0x01),
    RC4(0x02);

    private final int value;

    CryptoMode(int value) {
      this.value = value;
    }

    public int getValue() {
      return value;
    }
  }

  /** Generate a random 160-bit private key and its public key. */
  public void generateKeyPair() {
    byte[] bytes = new byte[20];
    random.nextBytes(bytes);
    generateKeyPair(bytes);
  }

  /**
   * Use a chosen private key (known-answer tests).
   *
   * @param privateKeyBytes big-endian private exponent
   */
  public void generateKeyPair(byte[] privateKeyBytes) {
    this.privateKey = new BigInteger(1, privateKeyBytes);
    this.publicKey = DH_G.modPow(privateKey, DH_P);
  }

  /**
   * The public key to send to the peer.
   *
   * @return 96 bytes, big-endian, zero padded on the left
   */
  public byte[] getPublicKey() {
    return fixedLength(publicKey);
  }

  /**
   * Compute the shared secret S.
   *
   * @param peerPublicKey the peer's 96-byte public key
   * @throws IllegalArgumentException if the key is not a valid group element (0, 1, P-1 or larger)
   */
  public void computeSecret(byte[] peerPublicKey) {
    BigInteger peerKey = new BigInteger(1, peerPublicKey);
    if (peerKey.compareTo(BigInteger.ONE) <= 0 || peerKey.compareTo(DH_P.subtract(BigInteger.ONE)) >= 0) {
      throw new IllegalArgumentException("The peer's public key is not a valid Diffie-Hellman value");
    }
    this.secret = fixedLength(peerKey.modPow(privateKey, DH_P));
  }

  /**
   * The shared secret S.
   *
   * @return 96 bytes
   */
  public byte[] getSecret() {
    return secret.clone();
  }

  private static byte[] fixedLength(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[KEY_BYTES];
    if (raw.length <= KEY_BYTES) {
      System.arraycopy(raw, 0, fixed, KEY_BYTES - raw.length, raw.length);
    } else {
      System.arraycopy(raw, raw.length - KEY_BYTES, fixed, 0, KEY_BYTES);
    }
    return fixed;
  }

  /**
   * SHA-1 of the concatenation of a label and byte strings, as used for req1, req2, req3, keyA and keyB.
   *
   * @param label the text label, for example "req1"
   * @param parts the byte strings that follow it
   * @return 20 bytes
   */
  public static byte[] hash(String label, byte[]... parts) {
    try {
      // SHA-1 is what the Message Stream Encryption handshake specifies for deriving its keys and matching
      // the info-hash. It hides traffic from simple filters and is not relied on for secrecy. See SECURITY.md.
      MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
      sha1.update(label.getBytes(StandardCharsets.US_ASCII));
      for (byte[] part : parts) {
        sha1.update(part);
      }
      return sha1.digest();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-1 is not available", e);
    }
  }

  /**
   * Key both RC4 streams: the initiator encrypts with keyA = HASH('keyA', S, SKEY) and decrypts with keyB, the
   * responder the other way round. Each stream throws away its first 1024 bytes.
   *
   * @param infoHash SKEY, the torrent's info hash
   * @param isInitiator true on the side that opened the connection
   */
  public void initializeCiphers(byte[] infoHash, boolean isInitiator) {
    byte[] keyA = hash("keyA", secret, infoHash);
    byte[] keyB = hash("keyB", secret, infoHash);
    sendCipher = new Rc4(isInitiator ? keyA : keyB, RC4_DISCARD);
    receiveCipher = new Rc4(isInitiator ? keyB : keyA, RC4_DISCARD);
  }

  /**
   * Encrypt data for sending.
   *
   * @param plaintext plain data
   * @return encrypted data
   */
  public byte[] encrypt(byte[] plaintext) {
    if (sendCipher == null) {
      throw new IllegalStateException("Ciphers not initialized");
    }
    return sendCipher.update(plaintext);
  }

  /**
   * Decrypt received data.
   *
   * @param ciphertext encrypted data
   * @return plain data
   */
  public byte[] decrypt(byte[] ciphertext) {
    if (receiveCipher == null) {
      throw new IllegalStateException("Ciphers not initialized");
    }
    return receiveCipher.update(ciphertext);
  }

  /** The RC4 stream cipher. */
  public static final class Rc4 {
    private final int[] state = new int[256];
    private int x;
    private int y;

    /**
     * Key the cipher and throw away the start of the keystream.
     *
     * @param key the key
     * @param discard number of keystream bytes to drop
     */
    public Rc4(byte[] key, int discard) {
      for (int i = 0; i < 256; i++) {
        state[i] = i;
      }
      int j = 0;
      for (int i = 0; i < 256; i++) {
        j = (j + state[i] + (key[i % key.length] & 0xFF)) & 0xFF;
        swap(i, j);
      }
      for (int i = 0; i < discard; i++) {
        next();
      }
    }

    /**
     * XOR data with the next keystream bytes (encrypts and decrypts alike).
     *
     * @param data input
     * @return output of the same length
     */
    public byte[] update(byte[] data) {
      byte[] result = Arrays.copyOf(data, data.length);
      process(result, 0, result.length);
      return result;
    }

    /**
     * XOR part of a buffer in place.
     *
     * @param buffer buffer
     * @param offset first byte
     * @param length number of bytes
     */
    public void process(byte[] buffer, int offset, int length) {
      for (int i = 0; i < length; i++) {
        buffer[offset + i] ^= (byte) next();
      }
    }

    private int next() {
      x = (x + 1) & 0xFF;
      y = (y + state[x]) & 0xFF;
      swap(x, y);
      return state[(state[x] + state[y]) & 0xFF];
    }

    private void swap(int i, int j) {
      int temp = state[i];
      state[i] = state[j];
      state[j] = temp;
    }
  }
}
