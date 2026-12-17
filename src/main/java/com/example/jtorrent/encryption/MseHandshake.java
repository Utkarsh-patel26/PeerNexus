package com.example.jtorrent.encryption;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collection;
import java.util.Random;

/**
 * The Message Stream Encryption handshake.
 *
 * <pre>
 * A (initiator) -> B: Ya, PadA
 * B -> A:             Yb, PadB
 * A -> B:             HASH('req1', S), HASH('req2', SKEY) xor HASH('req3', S),
 *                     ENCRYPT(VC, crypto_provide, len(PadC), PadC, len(IA)), ENCRYPT(IA)
 * B -> A:             ENCRYPT(VC, crypto_select, len(PadD), PadD), ENCRYPT2(payload stream)
 * </pre>
 *
 * VC is eight zero bytes, pads are at most 512 bytes. This implementation sends no IA (the BitTorrent handshake goes
 * after the negotiation) but accepts one.
 */
public final class MseHandshake {

  private static final int MAX_PAD = 512;
  private static final int VC_LENGTH = 8;
  private static final SecureRandom DEFAULT_RANDOM = new SecureRandom();

  /** The negotiated byte streams and whether they are encrypted. */
  public record Channel(InputStream in, OutputStream out, boolean encrypted) {
  }

  private MseHandshake() {
  }

  /**
   * Run the initiator side on a fresh connection.
   *
   * @param in the connection's input
   * @param out the connection's output
   * @param infoHash SKEY, the torrent being asked for
   * @param mode ENABLED offers RC4 and plaintext, FORCED offers RC4 only
   * @return the streams to use from now on
   * @throws IOException if the peer does not speak MSE, picks something not offered, or the connection fails
   */
  public static Channel initiate(InputStream in, OutputStream out, byte[] infoHash, EncryptionMode mode)
      throws IOException {
    return initiate(in, out, infoHash, mode, DEFAULT_RANDOM);
  }

  /**
   * Initiator with a chosen source of randomness.
   *
   * @param in input
   * @param out output
   * @param infoHash SKEY
   * @param mode encryption mode, not DISABLED
   * @param random source of the private key and pads
   * @return the streams to use from now on
   * @throws IOException on failure
   */
  public static Channel initiate(InputStream in, OutputStream out, byte[] infoHash, EncryptionMode mode,
      Random random) throws IOException {
    if (mode == EncryptionMode.DISABLED) {
      throw new IllegalArgumentException("Encryption is disabled");
    }
    int provide = mode == EncryptionMode.FORCED ? MessageStreamEncryption.CryptoMode.RC4.getValue()
        : MessageStreamEncryption.CryptoMode.RC4.getValue() | MessageStreamEncryption.CryptoMode.PLAINTEXT.getValue();
    return initiate(in, out, infoHash, provide, random);
  }

  /**
   * Initiator that offers exactly the crypto methods in {@code provide} (the bits of crypto_provide). Kept apart so a
   * peer that offers plaintext only, which no mode of ours does, can be played in tests.
   */
  static Channel initiate(InputStream in, OutputStream out, byte[] infoHash, int provide, Random random)
      throws IOException {
    MessageStreamEncryption dh = new MessageStreamEncryption();
    byte[] privateKey = new byte[20];
    random.nextBytes(privateKey);
    dh.generateKeyPair(privateKey);

    out.write(dh.getPublicKey());
    out.write(randomBytes(random, random.nextInt(MAX_PAD + 1)));
    out.flush();

    byte[] peerKey = readFully(in, MessageStreamEncryption.KEY_BYTES);
    try {
      dh.computeSecret(peerKey);
    } catch (IllegalArgumentException e) {
      throw new MseException(e.getMessage());
    }
    byte[] secret = dh.getSecret();
    dh.initializeCiphers(infoHash, true);

    byte[] padC = randomBytes(random, random.nextInt(MAX_PAD + 1));
    byte[] req2 = MessageStreamEncryption.hash("req2", infoHash);
    byte[] req3 = MessageStreamEncryption.hash("req3", secret);
    byte[] encrypted = new byte[VC_LENGTH + 4 + 2 + padC.length + 2];
    java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(encrypted);
    buffer.put(new byte[VC_LENGTH]).putInt(provide).putShort((short) padC.length).put(padC).putShort((short) 0);
    out.write(MessageStreamEncryption.hash("req1", secret));
    out.write(xor(req2, req3));
    out.write(dh.encrypt(encrypted));
    out.flush();

    // find the (encrypted) verification constant after PadB
    byte[] marker = new MessageStreamEncryption.Rc4(MessageStreamEncryption.hash("keyB", secret, infoHash),
        MessageStreamEncryption.RC4_DISCARD).update(new byte[VC_LENGTH]);
    skipUntil(in, marker, MAX_PAD + VC_LENGTH);
    dh.decrypt(marker); // advance the receive stream past VC

    byte[] header = dh.decrypt(readFully(in, 4 + 2));
    int select = java.nio.ByteBuffer.wrap(header).getInt();
    int padD = java.nio.ByteBuffer.wrap(header, 4, 2).getShort() & 0xFFFF;
    if (padD > MAX_PAD) {
      throw new MseException("PadD is too long: " + padD);
    }
    dh.decrypt(readFully(in, padD));
    if (select != MessageStreamEncryption.CryptoMode.RC4.getValue()
        && select != MessageStreamEncryption.CryptoMode.PLAINTEXT.getValue()) {
      throw new MseException("The peer selected an unknown crypto method " + select);
    }
    if ((select & provide) == 0) {
      throw new MseException("The peer selected a crypto method we did not offer: " + select);
    }
    if (select == MessageStreamEncryption.CryptoMode.PLAINTEXT.getValue()) {
      return new Channel(in, out, false);
    }
    return new Channel(new Rc4InputStream(in, dh), new Rc4OutputStream(out, dh), true);
  }

  /**
   * Run the responder side.
   *
   * @param in the connection's input
   * @param out the connection's output
   * @param alreadyRead bytes already taken from the input (they are the first bytes of Ya)
   * @param infoHashes the torrents we could be asked for; the one named by the peer is found among them
   * @param mode ENABLED accepts RC4 and plaintext, FORCED RC4 only
   * @param infoHashOut receives the info hash the peer asked for (length 20 array to fill), may be null
   * @return the streams to use from now on
   * @throws IOException if the peer asks for no known torrent, offers nothing acceptable, or the connection fails
   */
  public static Channel respond(InputStream in, OutputStream out, byte[] alreadyRead, Collection<byte[]> infoHashes,
      EncryptionMode mode, byte[] infoHashOut) throws IOException {
    return respond(in, out, alreadyRead, infoHashes, mode, infoHashOut, DEFAULT_RANDOM);
  }

  /**
   * Responder with a chosen source of randomness.
   *
   * @param in input
   * @param out output
   * @param alreadyRead bytes already read
   * @param infoHashes candidate torrents
   * @param mode encryption mode, not DISABLED
   * @param infoHashOut receives the requested info hash, may be null
   * @param random source of the private key and pads
   * @return the streams to use from now on
   * @throws IOException on failure
   */
  public static Channel respond(InputStream in, OutputStream out, byte[] alreadyRead, Collection<byte[]> infoHashes,
      EncryptionMode mode, byte[] infoHashOut, Random random) throws IOException {
    if (mode == EncryptionMode.DISABLED) {
      throw new IllegalArgumentException("Encryption is disabled");
    }
    InputStream source = alreadyRead == null || alreadyRead.length == 0 ? in
        : new SequenceInputStream(new ByteArrayInputStream(alreadyRead), in);
    MessageStreamEncryption dh = new MessageStreamEncryption();
    byte[] privateKey = new byte[20];
    random.nextBytes(privateKey);
    dh.generateKeyPair(privateKey);

    byte[] peerKey = readFully(source, MessageStreamEncryption.KEY_BYTES);
    try {
      dh.computeSecret(peerKey);
    } catch (IllegalArgumentException e) {
      throw new MseException(e.getMessage());
    }
    byte[] secret = dh.getSecret();
    out.write(dh.getPublicKey());
    out.write(randomBytes(random, random.nextInt(MAX_PAD + 1)));
    out.flush();

    skipUntil(source, MessageStreamEncryption.hash("req1", secret), MAX_PAD + 20);
    byte[] masked = readFully(source, 20);
    byte[] req2 = xor(masked, MessageStreamEncryption.hash("req3", secret));
    byte[] infoHash = null;
    for (byte[] candidate : infoHashes) {
      if (MessageDigest.isEqual(req2, MessageStreamEncryption.hash("req2", candidate))) {
        infoHash = candidate;
        break;
      }
    }
    if (infoHash == null) {
      throw new MseException("The peer asked for a torrent we do not serve");
    }
    if (infoHashOut != null) {
      System.arraycopy(infoHash, 0, infoHashOut, 0, 20);
    }
    dh.initializeCiphers(infoHash, false);

    byte[] vc = dh.decrypt(readFully(source, VC_LENGTH));
    if (!Arrays.equals(vc, new byte[VC_LENGTH])) {
      throw new MseException("The verification constant is not zero");
    }
    byte[] header = dh.decrypt(readFully(source, 4 + 2));
    int provide = java.nio.ByteBuffer.wrap(header).getInt();
    int padC = java.nio.ByteBuffer.wrap(header, 4, 2).getShort() & 0xFFFF;
    if (padC > MAX_PAD) {
      throw new MseException("PadC is too long: " + padC);
    }
    dh.decrypt(readFully(source, padC));
    int iaLength = java.nio.ByteBuffer.wrap(dh.decrypt(readFully(source, 2))).getShort() & 0xFFFF;
    byte[] ia = dh.decrypt(readFully(source, iaLength));

    int rc4 = MessageStreamEncryption.CryptoMode.RC4.getValue();
    int plain = MessageStreamEncryption.CryptoMode.PLAINTEXT.getValue();
    int select;
    if ((provide & rc4) != 0) {
      select = rc4;
    } else if ((provide & plain) != 0 && mode == EncryptionMode.ENABLED) {
      select = plain;
    } else {
      throw new MseException("The peer offered no crypto method we accept (offered " + provide + ")");
    }
    byte[] padD = randomBytes(random, random.nextInt(MAX_PAD + 1));
    byte[] reply = new byte[VC_LENGTH + 4 + 2 + padD.length];
    java.nio.ByteBuffer.wrap(reply).put(new byte[VC_LENGTH]).putInt(select).putShort((short) padD.length).put(padD);
    out.write(dh.encrypt(reply));
    out.flush();

    InputStream payload = select == rc4 ? new Rc4InputStream(source, dh) : source;
    if (ia.length > 0) {
      payload = new SequenceInputStream(new ByteArrayInputStream(ia), payload);
    }
    return new Channel(payload, select == rc4 ? new Rc4OutputStream(out, dh) : out, select == rc4);
  }

  private static byte[] randomBytes(Random random, int length) {
    byte[] bytes = new byte[length];
    random.nextBytes(bytes);
    return bytes;
  }

  private static byte[] xor(byte[] a, byte[] b) {
    byte[] result = new byte[a.length];
    for (int i = 0; i < a.length; i++) {
      result[i] = (byte) (a[i] ^ b[i]);
    }
    return result;
  }

  static byte[] readFully(InputStream in, int length) throws IOException {
    byte[] data = new byte[length];
    int read = 0;
    while (read < length) {
      int n = in.read(data, read, length - read);
      if (n < 0) {
        throw new EOFException("The connection closed during the encryption handshake");
      }
      read += n;
    }
    return data;
  }

  /** Consume input until the marker has been read; fails if it is not found within {@code limit} bytes. */
  private static void skipUntil(InputStream in, byte[] marker, int limit) throws IOException {
    byte[] window = new byte[marker.length];
    int filled = 0;
    for (int read = 0; read < limit; read++) {
      int b = in.read();
      if (b < 0) {
        throw new EOFException("The connection closed during the encryption handshake");
      }
      if (filled < window.length) {
        window[filled++] = (byte) b;
      } else {
        System.arraycopy(window, 1, window, 0, window.length - 1);
        window[window.length - 1] = (byte) b;
      }
      if (filled == window.length && Arrays.equals(window, marker)) {
        return;
      }
    }
    throw new MseException("The synchronisation marker was not found");
  }

  /** Raised when the peer breaks the protocol. */
  public static final class MseException extends IOException {
    private static final long serialVersionUID = 1L;

    MseException(String message) {
      super(message);
    }
  }

  private static final class Rc4InputStream extends InputStream {
    private final InputStream in;
    private final MessageStreamEncryption cipher;

    Rc4InputStream(InputStream in, MessageStreamEncryption cipher) {
      this.in = in;
      this.cipher = cipher;
    }

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int n = in.read(buffer, offset, length);
      if (n > 0) {
        byte[] plain = cipher.decrypt(Arrays.copyOfRange(buffer, offset, offset + n));
        System.arraycopy(plain, 0, buffer, offset, n);
      }
      return n;
    }

    @Override
    public int available() throws IOException {
      return in.available();
    }

    @Override
    public void close() throws IOException {
      in.close();
    }
  }

  private static final class Rc4OutputStream extends OutputStream {
    private final OutputStream out;
    private final MessageStreamEncryption cipher;

    Rc4OutputStream(OutputStream out, MessageStreamEncryption cipher) {
      this.out = out;
      this.cipher = cipher;
    }

    @Override
    public void write(int b) throws IOException {
      write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public synchronized void write(byte[] buffer, int offset, int length) throws IOException {
      out.write(cipher.encrypt(Arrays.copyOfRange(buffer, offset, offset + length)));
    }

    @Override
    public void flush() throws IOException {
      out.flush();
    }

    @Override
    public void close() throws IOException {
      out.close();
    }
  }
}
