package com.example.jtorrent.share;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The encryption of a private share: AES-256-GCM over fixed chunks. Every file has its own key, derived with HKDF-SHA256
 * from the share key and the file's number; the nonce is the chunk's number, so no nonce is ever used twice with a key;
 * the chunk number and whether the chunk is the last one are authenticated, so chunks cannot be reordered, dropped or
 * cut off at the end without the next read failing.
 */
public final class PrivateCipher {

  /** Plaintext bytes in a chunk. */
  public static final int CHUNK = 64 * 1024;
  /** Bytes the tag adds to a chunk. */
  public static final int TAG = 16;
  /** The length of a share key. */
  public static final int KEY_LENGTH = 32;

  private static final byte[] SALT = "peernexus private share v1".getBytes(StandardCharsets.UTF_8);

  private PrivateCipher() {
  }

  /** A wrong key, or data that was changed after it was encrypted. */
  public static final class AuthenticationException extends IOException {
    private static final long serialVersionUID = 1L;
    private final long chunk;
    private final int file;

    /**
     * Create the exception.
     *
     * @param message what to tell the person
     */
    public AuthenticationException(String message) {
      this(message, -1);
    }

    /**
     * Create the exception for a chunk that did not check out.
     *
     * @param message what to tell the person
     * @param chunk the number of the chunk (0 is the first) that failed
     */
    public AuthenticationException(String message, long chunk) {
      this(message, chunk, -1);
    }

    /**
     * Create the exception for a chunk of a known file.
     *
     * @param message what to tell the person
     * @param chunk the number of the chunk (0 is the first) that failed
     * @param file the number of the file in the share (0 is the manifest), or -1 when not known
     */
    public AuthenticationException(String message, long chunk, int file) {
      super(message);
      this.chunk = chunk;
      this.file = file;
    }

    /**
     * Which file of the share the failed chunk belongs to.
     *
     * @return the file number (0 is the manifest), or -1 when not known
     */
    public int file() {
      return file;
    }

    /**
     * Which chunk failed.
     *
     * @return the chunk number, or -1 when the data is cut off or the failure is not tied to a chunk
     */
    public long chunk() {
      return chunk;
    }
  }

  /**
   * How many chunks a file of this size is stored in.
   *
   * @param plainLength the size of the file
   * @return the number of chunks (an empty file has one)
   */
  public static long chunkCount(long plainLength) {
    return Math.max(1, (plainLength + CHUNK - 1) / CHUNK);
  }

  /**
   * Decrypt one chunk of a file, whichever chunk it is.
   *
   * @param shareKey the share key
   * @param fileNumber the file's number
   * @param chunk the chunk's number (0 is the first)
   * @param last whether it is the file's last chunk
   * @param ciphertext the chunk as stored (at most {@code CHUNK + TAG} bytes)
   * @return the plaintext of the chunk
   * @throws AuthenticationException if the key is wrong or the chunk was changed
   */
  public static byte[] decryptChunk(byte[] shareKey, int fileNumber, long chunk, boolean last, byte[] ciphertext)
      throws AuthenticationException {
    requireKey(shareKey);
    if (ciphertext.length < TAG || ciphertext.length > CHUNK + TAG) {
      throw new AuthenticationException("A chunk has the wrong size", chunk);
    }
    try {
      return cipher(Cipher.DECRYPT_MODE, fileKey(shareKey, fileNumber), chunk, last).doFinal(ciphertext);
    } catch (GeneralSecurityException e) {
      throw new AuthenticationException("The key is wrong or the data was changed (chunk " + chunk + ")", chunk);
    }
  }

  /**
   * The size of a file once encrypted.
   *
   * @param plainLength the size of the file
   * @return its size as stored: every chunk gets a tag, and an empty file still has one (final) chunk
   */
  public static long encryptedLength(long plainLength) {
    long chunks = Math.max(1, (plainLength + CHUNK - 1) / CHUNK);
    return plainLength + chunks * TAG;
  }

  /**
   * Derive the key of one file.
   *
   * @param shareKey the 32-byte share key
   * @param fileNumber the file's number in the share (0 is the manifest)
   * @return the 32-byte file key
   */
  static byte[] fileKey(byte[] shareKey, int fileNumber) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(SALT, "HmacSHA256"));
      byte[] prk = mac.doFinal(shareKey);
      mac.init(new SecretKeySpec(prk, "HmacSHA256"));
      mac.update(("file-" + fileNumber).getBytes(StandardCharsets.UTF_8));
      mac.update((byte) 1);
      return mac.doFinal();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA256 is not available", e);
    }
  }

  private static Cipher cipher(int mode, byte[] fileKey, long chunk, boolean last) throws GeneralSecurityException {
    byte[] nonce = ByteBuffer.allocate(12).putInt(0).putLong(chunk).array();
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(mode, new SecretKeySpec(fileKey, "AES"), new GCMParameterSpec(TAG * 8, nonce));
    cipher.updateAAD(new byte[] {(byte) (last ? 1 : 0)});
    return cipher;
  }

  /**
   * Encrypt a stream.
   *
   * @param shareKey the share key
   * @param fileNumber the file's number
   * @param in the plaintext
   * @param out where the ciphertext goes
   * @throws IOException if reading or writing fails
   */
  public static void encrypt(byte[] shareKey, int fileNumber, InputStream in, OutputStream out) throws IOException {
    requireKey(shareKey);
    byte[] key = fileKey(shareKey, fileNumber);
    byte[] current = new byte[CHUNK];
    byte[] next = new byte[CHUNK];
    int currentLength = in.readNBytes(current, 0, CHUNK);
    long index = 0;
    try {
      while (true) {
        int nextLength = currentLength == CHUNK ? in.readNBytes(next, 0, CHUNK) : 0;
        boolean last = nextLength == 0;
        out.write(cipher(Cipher.ENCRYPT_MODE, key, index, last).doFinal(current, 0, currentLength));
        if (last) {
          return;
        }
        byte[] swap = current;
        current = next;
        next = swap;
        currentLength = nextLength;
        index++;
      }
    } catch (GeneralSecurityException e) {
      throw new IOException("Encryption failed: " + e.getMessage(), e);
    }
  }

  /**
   * Decrypt a stream, checking every chunk before any of its bytes is written.
   *
   * @param shareKey the share key
   * @param fileNumber the file's number
   * @param in the ciphertext
   * @param out where the plaintext goes
   * @throws AuthenticationException if the key is wrong or a chunk was changed, reordered or cut off
   * @throws IOException if reading or writing fails
   */
  public static void decrypt(byte[] shareKey, int fileNumber, InputStream in, OutputStream out) throws IOException {
    requireKey(shareKey);
    byte[] key = fileKey(shareKey, fileNumber);
    int size = CHUNK + TAG;
    byte[] current = new byte[size];
    byte[] next = new byte[size];
    int currentLength = in.readNBytes(current, 0, size);
    if (currentLength < TAG) {
      throw new AuthenticationException("The data is too short: it was cut off");
    }
    long index = 0;
    while (true) {
      int nextLength = currentLength == size ? in.readNBytes(next, 0, size) : 0;
      boolean last = nextLength == 0;
      try {
        out.write(cipher(Cipher.DECRYPT_MODE, key, index, last).doFinal(current, 0, currentLength));
      } catch (GeneralSecurityException e) {
        throw new AuthenticationException("The key is wrong or the data was changed (chunk " + index + ")", index);
      }
      if (last) {
        return;
      }
      if (nextLength < TAG) {
        throw new AuthenticationException("The data is too short: it was cut off");
      }
      byte[] swap = current;
      current = next;
      next = swap;
      currentLength = nextLength;
      index++;
    }
  }

  private static void requireKey(byte[] shareKey) {
    if (shareKey == null || shareKey.length != KEY_LENGTH) {
      throw new IllegalArgumentException("A share key is 32 bytes");
    }
  }
}
