package com.example.jtorrent.room;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;

/**
 * How the nodes of a room reach each other: an encrypted stream to a node named by its NodeId. The real one goes through
 * a relay (see {@link RelayRoomTransport}); tests may supply others.
 */
public interface RoomTransport extends AutoCloseable {

  /** An open connection to another node. */
  interface Link extends AutoCloseable {
    /** @return what the other node sends */
    InputStream in();

    /** @return where to write to the other node */
    OutputStream out();

    /** @return the NodeId of the other node, proven by the encrypted handshake */
    byte[] peerNodeId();

    @Override
    void close();
  }

  /** Called with every connection that a node made to a room this node hosts. */
  @FunctionalInterface
  interface Acceptor {
    /**
     * A node connected.
     *
     * @param link the connection; the acceptor owns it from now on
     */
    void accepted(Link link);
  }

  /**
   * Connect to a node.
   *
   * @param nodeId the NodeId to reach
   * @param roomTag the tag of the room (see {@link #tagFor})
   * @param timeout how long to wait
   * @return the open connection
   * @throws IOException if the node cannot be reached or is not who it should be
   */
  Link dial(byte[] nodeId, byte[] roomTag, Duration timeout) throws IOException;

  /**
   * Accept connections for a room.
   *
   * @param roomTag the tag of the room
   * @param acceptor receives every connection
   */
  void listen(byte[] roomTag, Acceptor acceptor);

  /**
   * Stop accepting connections for a room.
   *
   * @param roomTag the tag of the room
   */
  void unlisten(byte[] roomTag);

  /** @return whether the relay runs on the host's own computer, so that the room cannot outlive it there */
  default boolean relayIsHost() {
    return false;
  }

  /**
   * Get ready to take over a room whose relay runs on its host's computer: open a relay here.
   *
   * @return the address for the others, or null when the relay stays where it is
   * @throws IOException if none can be opened
   */
  default URI prepareToHost() throws IOException {
    return null;
  }

  /** Close what {@link #prepareToHost} opened: the room stays with its host. */
  default void abandonHosting() {
    // nothing was opened
  }

  /**
   * Check that a relay answers.
   *
   * @param relay its address
   * @throws IOException if it cannot be reached
   */
  default void probe(URI relay) throws IOException {
    // the relay stays where it is
  }

  /**
   * Use another relay from now on.
   *
   * @param relay its address
   */
  default void moveTo(URI relay) {
    // the relay stays where it is
  }

  /** @return whether this node is reachable by others right now (its relay connection is up) */
  boolean isReady();

  @Override
  void close();

  /**
   * The 32 bytes that a node asks a relay for when it wants a connection to a room's host. They say what the session is
   * for without giving the room away to the relay: a hash of the room id.
   *
   * @param roomId the 16-byte room id
   * @return 32 bytes, starting with the room marker
   */
  static byte[] tagFor(byte[] roomId) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(concat("peernexus-room-tag".getBytes(
          java.nio.charset.StandardCharsets.US_ASCII), roomId));
      byte[] tag = new byte[32];
      System.arraycopy(MARKER, 0, tag, 0, MARKER.length);
      System.arraycopy(hash, 0, tag, MARKER.length, tag.length - MARKER.length);
      return tag;
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Whether a connect request is meant for a room.
   *
   * @param tag the 32 bytes of the request
   * @return true when it starts with the room marker
   */
  static boolean isRoomTag(byte[] tag) {
    return tag != null && tag.length >= MARKER.length && Arrays.equals(Arrays.copyOf(tag, MARKER.length), MARKER);
  }

  /** The first bytes of every room tag. */
  byte[] MARKER = {'P', 'N', 'X', 'R', 'O', 'O', 'M', '1'};

  private static byte[] concat(byte[] a, byte[] b) {
    byte[] out = Arrays.copyOf(a, a.length + b.length);
    System.arraycopy(b, 0, out, a.length, b.length);
    return out;
  }
}
