package com.example.jtorrent.noise;

import java.io.ByteArrayOutputStream;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import javax.crypto.AEADBadTagException;

/**
 * A Noise handshake (Noise spec section 5.3) for the two patterns PeerNexus uses, with 25519, ChaChaPoly and SHA256:
 * IK when the initiator already knows the responder's static key (from the link) and XX otherwise.
 */
public final class HandshakeState {

  /** The handshake patterns. */
  public enum Pattern {
    /** {@code <- s ... -> e, es, s, ss  <- e, ee, se}. */
    IK("Noise_IK_25519_ChaChaPoly_SHA256", List.of(List.of("e", "es", "s", "ss"), List.of("e", "ee", "se"))),
    /** {@code -> e  <- e, ee, s, es  -> s, se}. */
    XX("Noise_XX_25519_ChaChaPoly_SHA256", List.of(List.of("e"), List.of("e", "ee", "s", "es"),
        List.of("s", "se")));

    final String protocolName;
    final List<List<String>> messages;

    Pattern(String protocolName, List<List<String>> messages) {
      this.protocolName = protocolName;
      this.messages = messages;
    }

    /**
     * How many handshake messages the pattern has.
     *
     * @return 2 for IK, 3 for XX
     */
    public int messageCount() {
      return messages.size();
    }
  }

  private static final int TAG = 16;

  private final Pattern pattern;
  private final boolean initiator;
  private final SymmetricState symmetric;
  private final X25519.Pair localStatic;
  private final byte[] fixedEphemeral;
  private final SecureRandom random;
  private X25519.Pair localEphemeral;
  private byte[] remoteStatic;
  private byte[] remoteEphemeral;
  private int index;
  private CipherState[] split;

  /**
   * Start a handshake.
   *
   * @param pattern IK or XX
   * @param initiator true for the side that sends the first message
   * @param prologue data both sides must agree on (mixed into the hash)
   * @param localStatic this side's static key pair
   * @param remoteStatic the responder's static public key, for the IK initiator; null otherwise
   * @param fixedEphemeral a fixed ephemeral private key for test vectors, or null for a random one
   * @param random the randomness for the ephemeral key
   */
  public HandshakeState(Pattern pattern, boolean initiator, byte[] prologue, X25519.Pair localStatic,
      byte[] remoteStatic, byte[] fixedEphemeral, SecureRandom random) {
    this.pattern = pattern;
    this.initiator = initiator;
    this.localStatic = localStatic;
    this.remoteStatic = remoteStatic == null ? null : remoteStatic.clone();
    this.fixedEphemeral = fixedEphemeral;
    this.random = random;
    this.symmetric = new SymmetricState(pattern.protocolName);
    symmetric.mixHash(prologue);
    if (pattern == Pattern.IK) {
      if (initiator) {
        if (remoteStatic == null) {
          throw new IllegalArgumentException("The IK initiator must know the responder's static key");
        }
        symmetric.mixHash(remoteStatic);
      } else {
        symmetric.mixHash(localStatic.publicKey());
      }
    }
  }

  /**
   * Whether this side writes the next message.
   *
   * @return true when it is this side's turn to send
   */
  public boolean isMyTurn() {
    return (index % 2 == 0) == initiator;
  }

  /**
   * How many handshake messages were written or read.
   *
   * @return 0 at the start
   */
  public int messagesDone() {
    return index;
  }

  /**
   * Whether every handshake message has been sent and received.
   *
   * @return true when {@link #split()} can be called
   */
  public boolean isComplete() {
    return index == pattern.messages.size();
  }

  /**
   * Write the next handshake message.
   *
   * @param payload the payload to carry (encrypted once a key is mixed in)
   * @return the message
   * @throws GeneralSecurityException if a Diffie-Hellman fails
   */
  public byte[] writeMessage(byte[] payload) throws GeneralSecurityException {
    if (isComplete() || !isMyTurn()) {
      throw new IllegalStateException("It is not this side's turn to write");
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (String token : pattern.messages.get(index)) {
      switch (token) {
        case "e" -> {
          localEphemeral = fixedEphemeral != null ? X25519.fromPrivate(fixedEphemeral) : X25519.generate(random);
          out.writeBytes(localEphemeral.publicKey());
          symmetric.mixHash(localEphemeral.publicKey());
        }
        case "s" -> out.writeBytes(symmetric.encryptAndHash(localStatic.publicKey()));
        default -> mixDh(token);
      }
    }
    out.writeBytes(symmetric.encryptAndHash(payload));
    advance();
    return out.toByteArray();
  }

  /**
   * Read the next handshake message.
   *
   * @param message the message
   * @return its payload
   * @throws GeneralSecurityException if it is malformed, altered or a Diffie-Hellman fails
   */
  public byte[] readMessage(byte[] message) throws GeneralSecurityException {
    if (isComplete() || isMyTurn()) {
      throw new IllegalStateException("It is not this side's turn to read");
    }
    int at = 0;
    for (String token : pattern.messages.get(index)) {
      switch (token) {
        case "e" -> {
          if (message.length - at < X25519.LENGTH) {
            throw new AEADBadTagException("The handshake message is too short");
          }
          remoteEphemeral = Arrays.copyOfRange(message, at, at + X25519.LENGTH);
          at += X25519.LENGTH;
          symmetric.mixHash(remoteEphemeral);
        }
        case "s" -> {
          int length = X25519.LENGTH + (symmetric.hasKey() ? TAG : 0);
          if (message.length - at < length) {
            throw new AEADBadTagException("The handshake message is too short");
          }
          remoteStatic = symmetric.decryptAndHash(Arrays.copyOfRange(message, at, at + length));
          at += length;
        }
        default -> mixDh(token);
      }
    }
    byte[] payload = symmetric.decryptAndHash(Arrays.copyOfRange(message, at, message.length));
    advance();
    return payload;
  }

  private void mixDh(String token) throws GeneralSecurityException {
    // the first letter is the initiator's key, the second the responder's
    boolean initiatorEphemeral = token.charAt(0) == 'e';
    boolean responderEphemeral = token.charAt(1) == 'e';
    byte[] mine;
    byte[] theirs;
    if (initiator) {
      mine = initiatorEphemeral ? localEphemeral.privateKey() : localStatic.privateKey();
      theirs = responderEphemeral ? remoteEphemeral : remoteStatic;
    } else {
      mine = responderEphemeral ? localEphemeral.privateKey() : localStatic.privateKey();
      theirs = initiatorEphemeral ? remoteEphemeral : remoteStatic;
    }
    symmetric.mixKey(X25519.dh(mine, theirs));
  }

  private void advance() {
    index++;
    if (isComplete()) {
      split = symmetric.split();
    }
  }

  /**
   * The two transport ciphers once the handshake is complete.
   *
   * @return {sending, receiving} for this side
   */
  public CipherState[] split() {
    if (split == null) {
      throw new IllegalStateException("The handshake is not complete");
    }
    return initiator ? new CipherState[] {split[0], split[1]} : new CipherState[] {split[1], split[0]};
  }

  /**
   * The handshake hash, the same on both sides when they talk to each other.
   *
   * @return 32 bytes
   */
  public byte[] handshakeHash() {
    return symmetric.handshakeHash();
  }

  /**
   * The other side's static public key, once a message carried it (or from the start for the IK initiator).
   *
   * @return 32 bytes, or null
   */
  public byte[] remoteStatic() {
    return remoteStatic == null ? null : remoteStatic.clone();
  }
}
