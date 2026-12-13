package com.example.jtorrent.noise;

import java.security.GeneralSecurityException;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** The Noise CipherState for ChaChaPoly: a key and a 64-bit nonce counter (Noise spec section 5.1). */
public final class CipherState {

  private static final long MAX_NONCE = -1L; // 2^64 - 1, reserved for rekey

  private byte[] key;
  private long nonce;

  /** No key yet: encryption passes data through. */
  public CipherState() {
  }

  void initializeKey(byte[] newKey) {
    this.key = newKey == null ? null : newKey.clone();
    this.nonce = 0;
  }

  /**
   * Whether a key is set.
   *
   * @return true once the handshake has mixed in a key
   */
  public boolean hasKey() {
    return key != null;
  }

  /**
   * The next nonce.
   *
   * @return how many messages this state has encrypted or decrypted
   */
  public long nonce() {
    return nonce;
  }

  /**
   * Encrypt with associated data.
   *
   * @param ad the associated data
   * @param plaintext the plaintext
   * @return ciphertext with the 16-byte tag, or the plaintext when there is no key
   */
  public byte[] encryptWithAd(byte[] ad, byte[] plaintext) {
    if (key == null) {
      return plaintext.clone();
    }
    checkNonce();
    byte[] out = run(Cipher.ENCRYPT_MODE, key, nonce, ad, plaintext);
    nonce++;
    return out;
  }

  /**
   * Decrypt with associated data.
   *
   * @param ad the associated data
   * @param ciphertext the ciphertext with its tag
   * @return the plaintext
   * @throws AEADBadTagException if the ciphertext or the associated data was altered
   */
  public byte[] decryptWithAd(byte[] ad, byte[] ciphertext) throws AEADBadTagException {
    if (key == null) {
      return ciphertext.clone();
    }
    checkNonce();
    try {
      byte[] out = cipher(Cipher.DECRYPT_MODE, key, nonce, ad).doFinal(ciphertext);
      nonce++;
      return out;
    } catch (AEADBadTagException e) {
      throw e;
    } catch (GeneralSecurityException e) {
      throw new AEADBadTagException("Could not decrypt: " + e.getMessage());
    }
  }

  /** Replace the key by one derived from it (Noise section 11.3); the nonce keeps counting. */
  public void rekey() {
    byte[] next = run(Cipher.ENCRYPT_MODE, key, MAX_NONCE, new byte[0], new byte[32]);
    key = java.util.Arrays.copyOf(next, 32);
  }

  private void checkNonce() {
    if (nonce == MAX_NONCE) {
      throw new IllegalStateException("The nonce is used up; the channel must be closed");
    }
  }

  private static byte[] run(int mode, byte[] key, long n, byte[] ad, byte[] data) {
    try {
      return cipher(mode, key, n, ad).doFinal(data);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("ChaCha20-Poly1305 failed", e);
    }
  }

  private static Cipher cipher(int mode, byte[] key, long n, byte[] ad) throws GeneralSecurityException {
    byte[] iv = new byte[12];
    for (int i = 0; i < 8; i++) {
      iv[4 + i] = (byte) (n >>> (8 * i));
    }
    Cipher cipher = Cipher.getInstance("ChaCha20-Poly1305");
    cipher.init(mode, new SecretKeySpec(key, "ChaCha20"), new IvParameterSpec(iv));
    cipher.updateAAD(ad);
    return cipher;
  }
}
