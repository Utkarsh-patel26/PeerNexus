package com.example.jtorrent.noise;

import com.example.jtorrent.identity.NodeIdentity;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.function.LongSupplier;

/**
 * The encrypted, authenticated channel between two PeerNexus nodes, over any byte stream (direct TCP, uTP or a relay
 * session). A Noise handshake (IK when the initiator knows the responder's NodeId from the link, XX otherwise) binds
 * each side's static key to its Ed25519 NodeId: the static key is derived from the NodeId's key pair
 * ({@link NodeIdentity#noiseStaticPublic}), and each side names its NodeId in its handshake payload, which must match.
 * A relay or anyone else in the middle sees only ciphertext and cannot pose as either side.
 *
 * <p>Wire format: the initiator opens with {@link #MAGIC} and one byte naming the pattern ('I' or 'X'); every
 * handshake message and every transport record is a 2-byte big-endian length and that many bytes. A transport record
 * decrypts to a type byte (0 data, 1 rekey) and the data. A side rekeys its sending key after a rekey record, which it
 * sends after {@link Options#rekeyBytes} bytes or {@link Options#rekeyMillis} of time.
 */
public final class NoiseChannel {

  /** The first bytes of a PeerNexus connection; a plaintext BitTorrent handshake starts with 19, MSE with random bytes. */
  public static final byte[] MAGIC = {'P', 'N', 'X', 'N'};
  /** The largest handshake message accepted. */
  public static final int MAX_HANDSHAKE_MESSAGE = 1024;
  /** The largest transport record. */
  public static final int MAX_RECORD = 65535;
  private static final int TAG = 16;
  private static final int MAX_DATA = MAX_RECORD - TAG - 1;
  private static final byte[] NO_DATA = new byte[0];
  private static final byte DATA = 0;
  private static final byte REKEY = 1;
  private static final byte[] PROLOGUE = "peernexus-noise-v1".getBytes(StandardCharsets.US_ASCII);

  /**
   * When to rekey.
   *
   * @param rekeyBytes rekey after sending this many bytes with one key
   * @param rekeyMillis rekey after using one key this long
   * @param clock the clock
   */
  public record Options(long rekeyBytes, long rekeyMillis, LongSupplier clock) {
    /**
     * Rekey every 256 MiB or every hour.
     *
     * @return the defaults
     */
    public static Options defaults() {
      return new Options(256L * 1024 * 1024, 60 * 60 * 1000L, System::currentTimeMillis);
    }
  }

  /**
   * An open channel.
   *
   * @param in the decrypted input
   * @param out the encrypting output (data is sent on flush or when 16 KiB are buffered)
   * @param remoteNodeId the other side's NodeId, proven by the handshake
   * @param pattern the pattern that was used
   * @param handshakeHash the Noise handshake hash, the same on both sides
   * @param stats how often each direction rekeyed
   */
  public record Channel(InputStream in, OutputStream out, byte[] remoteNodeId, HandshakeState.Pattern pattern,
      byte[] handshakeHash, Stats stats) {
  }

  /** Counters for the channel. */
  public static final class Stats {
    private volatile long sendRekeys;
    private volatile long receiveRekeys;

    /**
     * How often the sending key was replaced.
     *
     * @return the count
     */
    public long sendRekeys() {
      return sendRekeys;
    }

    /**
     * How often the receiving key was replaced.
     *
     * @return the count
     */
    public long receiveRekeys() {
      return receiveRekeys;
    }
  }

  private NoiseChannel() {
  }

  /**
   * Whether the first bytes of a connection are a PeerNexus Noise handshake.
   *
   * @param first the bytes read so far (at least 4)
   * @return true when they start with {@link #MAGIC}
   */
  public static boolean startsLikeNoise(byte[] first) {
    return first.length >= MAGIC.length && Arrays.equals(Arrays.copyOf(first, MAGIC.length), MAGIC);
  }

  /**
   * Open a channel as the side that connected.
   *
   * @param in the stream's input
   * @param out the stream's output
   * @param me this node
   * @param expectedNodeId the NodeId the other side must have (IK), or null to learn it (XX)
   * @param options when to rekey
   * @return the channel
   * @throws IOException if the handshake fails or the other side is not the expected node
   */
  public static Channel initiate(InputStream in, OutputStream out, NodeIdentity me, byte[] expectedNodeId,
      Options options) throws IOException {
    HandshakeState.Pattern pattern = expectedNodeId == null ? HandshakeState.Pattern.XX : HandshakeState.Pattern.IK;
    byte patternByte = (byte) (pattern == HandshakeState.Pattern.IK ? 'I' : 'X');
    byte[] remoteStatic = expectedNodeId == null ? null : staticKeyOf(expectedNodeId);
    HandshakeState handshake = new HandshakeState(pattern, true, prologue(patternByte), myStatic(me), remoteStatic,
        null, new SecureRandom());
    DataInputStream input = new DataInputStream(in);
    ByteArrayOutputStream opening = new ByteArrayOutputStream();
    opening.writeBytes(MAGIC);
    opening.write(patternByte);
    byte[] remoteNodeId = null;
    try {
      while (!handshake.isComplete()) {
        if (handshake.isMyTurn()) {
          boolean carriesStatic = pattern == HandshakeState.Pattern.IK || handshake.messagesDone() == 2;
          byte[] message = handshake.writeMessage(carriesStatic ? me.nodeId() : new byte[0]);
          writeFrame(opening, message);
          out.write(opening.toByteArray());
          out.flush();
          opening.reset();
        } else {
          byte[] payload = handshake.readMessage(readFrame(input, MAX_HANDSHAKE_MESSAGE));
          if (payload.length > 0) {
            remoteNodeId = checkBinding(payload, handshake.remoteStatic());
          }
        }
      }
    } catch (GeneralSecurityException e) {
      throw new IOException("The encrypted handshake failed: " + e.getMessage(), e);
    }
    if (remoteNodeId == null) {
      throw new IOException("The other side did not say which node it is");
    }
    if (expectedNodeId != null && !Arrays.equals(remoteNodeId, expectedNodeId)) {
      throw new IOException("The other side is not the node named in the link");
    }
    return open(input, out, handshake, remoteNodeId, pattern, options);
  }

  /**
   * Open a channel as the side that was connected to.
   *
   * @param in the stream's input
   * @param out the stream's output
   * @param alreadyRead bytes the caller read to recognise the handshake ({@link #startsLikeNoise})
   * @param me this node
   * @param options when to rekey
   * @return the channel
   * @throws IOException if the handshake fails
   */
  public static Channel respond(InputStream in, OutputStream out, byte[] alreadyRead, NodeIdentity me,
      Options options) throws IOException {
    DataInputStream input = new DataInputStream(new SequenceInputStream(
        new java.io.ByteArrayInputStream(alreadyRead), in));
    byte[] magic = new byte[MAGIC.length];
    input.readFully(magic);
    if (!Arrays.equals(magic, MAGIC)) {
      throw new IOException("Not a PeerNexus encrypted connection");
    }
    int patternByte = input.read();
    HandshakeState.Pattern pattern;
    if (patternByte == 'I') {
      pattern = HandshakeState.Pattern.IK;
    } else if (patternByte == 'X') {
      pattern = HandshakeState.Pattern.XX;
    } else {
      throw new IOException("Unknown handshake pattern " + patternByte);
    }
    HandshakeState handshake = new HandshakeState(pattern, false, prologue((byte) patternByte), myStatic(me), null,
        null, new SecureRandom());
    byte[] remoteNodeId = null;
    try {
      while (!handshake.isComplete()) {
        if (handshake.isMyTurn()) {
          boolean carriesStatic = pattern == HandshakeState.Pattern.IK || handshake.messagesDone() == 1;
          ByteArrayOutputStream frame = new ByteArrayOutputStream();
          writeFrame(frame, handshake.writeMessage(carriesStatic ? me.nodeId() : new byte[0]));
          out.write(frame.toByteArray());
          out.flush();
        } else {
          byte[] payload = handshake.readMessage(readFrame(input, MAX_HANDSHAKE_MESSAGE));
          if (payload.length > 0) {
            remoteNodeId = checkBinding(payload, handshake.remoteStatic());
          }
        }
      }
    } catch (GeneralSecurityException e) {
      throw new IOException("The encrypted handshake failed: " + e.getMessage(), e);
    }
    if (remoteNodeId == null) {
      throw new IOException("The other side did not say which node it is");
    }
    return open(input, out, handshake, remoteNodeId, pattern, options);
  }

  private static byte[] prologue(byte patternByte) {
    byte[] prologue = Arrays.copyOf(PROLOGUE, PROLOGUE.length + 1);
    prologue[PROLOGUE.length] = patternByte;
    return prologue;
  }

  private static X25519.Pair myStatic(NodeIdentity me) {
    return X25519.fromPrivate(me.noiseStaticPrivate());
  }

  private static byte[] staticKeyOf(byte[] nodeId) throws IOException {
    try {
      return NodeIdentity.noiseStaticPublic(nodeId);
    } catch (IllegalArgumentException e) {
      throw new IOException("The NodeId is not a usable key: " + e.getMessage(), e);
    }
  }

  /** The payload names a NodeId; the static key the handshake proved must be the one derived from it. */
  private static byte[] checkBinding(byte[] payload, byte[] remoteStatic) throws IOException {
    if (payload.length != 32 || remoteStatic == null) {
      throw new IOException("The handshake payload is not a NodeId");
    }
    if (!Arrays.equals(staticKeyOf(payload), remoteStatic)) {
      throw new IOException("The other side's key does not belong to the NodeId it claims");
    }
    return payload.clone();
  }

  private static void writeFrame(ByteArrayOutputStream out, byte[] message) {
    out.write(message.length >>> 8);
    out.write(message.length);
    out.writeBytes(message);
  }

  private static byte[] readFrame(DataInputStream in, int max) throws IOException {
    int length = in.readUnsignedShort();
    if (length > max) {
      throw new IOException("A frame of " + length + " bytes is longer than " + max);
    }
    byte[] frame = new byte[length];
    in.readFully(frame);
    return frame;
  }

  private static Channel open(DataInputStream in, OutputStream out, HandshakeState handshake, byte[] remoteNodeId,
      HandshakeState.Pattern pattern, Options options) {
    CipherState[] ciphers = handshake.split();
    Stats stats = new Stats();
    return new Channel(new RecordInput(in, ciphers[1], stats), new RecordOutput(out, ciphers[0], options, stats),
        remoteNodeId, pattern, handshake.handshakeHash(), stats);
  }

  /** Reads and decrypts records. */
  private static final class RecordInput extends InputStream {
    private final DataInputStream in;
    private final CipherState cipher;
    private final Stats stats;
    // two arrays that grow to the biggest record seen and are used for every record after it
    private byte[] record = new byte[0];
    private byte[] buffer = new byte[0];
    private int limit;
    private int position;
    private boolean ended;

    RecordInput(DataInputStream in, CipherState cipher, Stats stats) {
      this.in = in;
      this.cipher = cipher;
      this.stats = stats;
    }

    private boolean fill() throws IOException {
      while (position >= limit) {
        if (ended) {
          return false;
        }
        int length;
        try {
          length = in.readUnsignedShort();
        } catch (EOFException e) {
          ended = true;
          return false;
        }
        if (record.length < length) {
          record = new byte[length];
          buffer = new byte[length];
        }
        in.readFully(record, 0, length);
        int plain;
        synchronized (cipher) {
          try {
            plain = cipher.decryptWithAd(NO_DATA, record, 0, length, buffer, 0);
          } catch (javax.crypto.AEADBadTagException e) {
            limit = 0;
            position = 0;
            throw new IOException("An encrypted record was altered or forged", e);
          }
          if (plain == 0 || buffer[0] != DATA && buffer[0] != REKEY) {
            throw new IOException("Unknown record type");
          }
          if (buffer[0] == REKEY) {
            cipher.rekey();
            stats.receiveRekeys++;
            limit = 0;
            position = 0;
            continue;
          }
        }
        limit = plain;
        position = 1;
      }
      return true;
    }

    @Override
    public synchronized int read() throws IOException {
      if (!fill()) {
        return -1;
      }
      return buffer[position++] & 0xff;
    }

    @Override
    public synchronized int read(byte[] b, int off, int len) throws IOException {
      if (len == 0) {
        return 0;
      }
      if (!fill()) {
        return -1;
      }
      int n = Math.min(len, limit - position);
      System.arraycopy(buffer, position, b, off, n);
      position += n;
      return n;
    }

    @Override
    public int available() {
      return Math.max(0, limit - position);
    }

    @Override
    public void close() throws IOException {
      in.close();
    }
  }

  /** Encrypts data into records. */
  private static final class RecordOutput extends OutputStream {
    private static final int BUFFER = 16 * 1024;
    private final OutputStream out;
    private final CipherState cipher;
    private final Options options;
    private final Stats stats;
    // The record being filled (its first byte is the record type) and the bytes that go on the wire (length, the
    // encrypted record): both are allocated once, as large as the biggest record can be.
    private final byte[] plain = new byte[1 + MAX_DATA];
    private final byte[] wire = new byte[(2 + 1 + MAX_DATA + 16) + (2 + 1 + 16)];
    private int filled = 1;
    private long bytesWithKey;
    private long keySince;

    RecordOutput(OutputStream out, CipherState cipher, Options options, Stats stats) {
      this.out = out;
      this.cipher = cipher;
      this.options = options;
      this.stats = stats;
      this.keySince = options.clock().getAsLong();
    }

    @Override
    public synchronized void write(int b) throws IOException {
      plain[filled++] = (byte) b;
      if (filled > BUFFER) {
        drain();
      }
    }

    @Override
    public synchronized void write(byte[] b, int off, int len) throws IOException {
      while (len > 0) {
        int n = Math.min(len, plain.length - filled);
        System.arraycopy(b, off, plain, filled, n);
        filled += n;
        off += n;
        len -= n;
        if (filled == plain.length) {
          drain();
        }
      }
      if (filled > BUFFER) {
        drain();
      }
    }

    @Override
    public synchronized void flush() throws IOException {
      if (filled > 1) {
        drain();
      }
      out.flush();
    }

    private void drain() throws IOException {
      plain[0] = DATA;
      send(filled);
      filled = 1;
    }

    /** Encrypt the first {@code length} bytes of {@code plain} as one record and write it. */
    private void send(int length) throws IOException {
      int sealed = cipher.encryptWithAd(NO_DATA, plain, 0, length, wire, 2);
      wire[0] = (byte) (sealed >>> 8);
      wire[1] = (byte) sealed;
      bytesWithKey += length;
      long now = options.clock().getAsLong();
      if (bytesWithKey >= options.rekeyBytes() || now - keySince >= options.rekeyMillis()) {
        // the key change goes in the same write as the record before it
        int rekeyAt = 2 + sealed;
        plain[0] = REKEY;
        int rekeyed = cipher.encryptWithAd(NO_DATA, plain, 0, 1, wire, rekeyAt + 2);
        wire[rekeyAt] = (byte) (rekeyed >>> 8);
        wire[rekeyAt + 1] = (byte) rekeyed;
        cipher.rekey();
        stats.sendRekeys++;
        bytesWithKey = 0;
        keySince = now;
        out.write(wire, 0, rekeyAt + 2 + rekeyed);
      } else {
        out.write(wire, 0, 2 + sealed);
      }
    }

    @Override
    public void close() throws IOException {
      flush();
      out.close();
    }
  }
}
