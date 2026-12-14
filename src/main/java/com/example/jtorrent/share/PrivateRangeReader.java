package com.example.jtorrent.share;

import java.io.IOException;

/**
 * Reads any range of the plaintext of one file of a private share while only its encrypted form is there (and maybe not
 * all of it yet): the chunks that hold the range are fetched, checked and decrypted, nothing else.
 */
public final class PrivateRangeReader {

  /** Where the encrypted bytes of the file come from. */
  public interface Source {
    /**
     * Read stored (encrypted) bytes.
     *
     * @param offset where in the encrypted file
     * @param length how many bytes
     * @return exactly that many bytes
     * @throws Exception if they cannot be had (not downloaded in time, a read fails)
     */
    byte[] read(long offset, int length) throws Exception;
  }

  private static final int STORED_CHUNK = PrivateCipher.CHUNK + PrivateCipher.TAG;

  private final byte[] shareKey;
  private final int fileNumber;
  private final long plainLength;
  private final Source source;
  private long cachedChunk = -1;
  private byte[] cachedPlain;

  /**
   * Create a reader.
   *
   * @param shareKey the key from the link
   * @param fileNumber the file's number in the share (1 for the first file)
   * @param plainLength the size of the plaintext, from the manifest
   * @param source gives the encrypted bytes
   */
  public PrivateRangeReader(byte[] shareKey, int fileNumber, long plainLength, Source source) {
    if (plainLength < 0) {
      throw new IllegalArgumentException("The size cannot be negative");
    }
    this.shareKey = shareKey.clone();
    this.fileNumber = fileNumber;
    this.plainLength = plainLength;
    this.source = source;
  }

  /**
   * The size of the plaintext.
   *
   * @return bytes
   */
  public long plainLength() {
    return plainLength;
  }

  /**
   * Read plaintext.
   *
   * @param offset where in the plaintext
   * @param length how many bytes are wanted (fewer come back at the end of the file)
   * @return the bytes; empty at or past the end
   * @throws PrivateCipher.AuthenticationException if a chunk was changed
   * @throws Exception if the encrypted bytes cannot be had
   */
  public synchronized byte[] read(long offset, int length) throws Exception {
    if (offset < 0 || length < 0) {
      throw new IllegalArgumentException("offset and length must not be negative");
    }
    if (offset >= plainLength || length == 0) {
      return new byte[0];
    }
    int wanted = (int) Math.min(length, plainLength - offset);
    byte[] result = new byte[wanted];
    int copied = 0;
    long position = offset;
    while (copied < wanted) {
      long chunk = position / PrivateCipher.CHUNK;
      byte[] plain = chunk(chunk);
      int inChunk = (int) (position - chunk * PrivateCipher.CHUNK);
      int take = Math.min(wanted - copied, plain.length - inChunk);
      if (take <= 0) {
        throw new IOException("A chunk is shorter than the manifest says");
      }
      System.arraycopy(plain, inChunk, result, copied, take);
      copied += take;
      position += take;
    }
    return result;
  }

  private byte[] chunk(long chunk) throws Exception {
    if (chunk == cachedChunk) {
      return cachedPlain;
    }
    long lastChunk = PrivateCipher.chunkCount(plainLength) - 1;
    long plainStart = chunk * PrivateCipher.CHUNK;
    int plainInChunk = (int) Math.min(PrivateCipher.CHUNK, plainLength - plainStart);
    byte[] stored = source.read(chunk * STORED_CHUNK, plainInChunk + PrivateCipher.TAG);
    if (stored == null || stored.length != plainInChunk + PrivateCipher.TAG) {
      throw new IOException("Short read of chunk " + chunk);
    }
    byte[] plain = PrivateCipher.decryptChunk(shareKey, fileNumber, chunk, chunk == lastChunk, stored);
    cachedChunk = chunk;
    cachedPlain = plain;
    return plain;
  }
}
