package com.example.jtorrent.holepunch;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.Optional;

/**
 * A BEP 55 {@code ut_holepunch} message: msg_type (1 byte), addr_type (1 byte, 0 = IPv4, 1 = IPv6), the address,
 * the port (2 bytes) and an error code (4 bytes).
 *
 * @param type RENDEZVOUS, CONNECT or ERROR
 * @param address the peer the message is about
 * @param errorCode 0, or one of the ERR_ codes in an ERROR message
 */
public record HolepunchMessage(int type, InetSocketAddress address, int errorCode) {

  /** "Please introduce me to this peer." */
  public static final int RENDEZVOUS = 0;
  /** "Connect to this peer now." */
  public static final int CONNECT = 1;
  /** The rendezvous failed. */
  public static final int ERROR = 2;
  /** The extension's name in the extension handshake. */
  public static final String NAME = "ut_holepunch";
  /** The target is not a peer the relaying node knows. */
  public static final int ERR_NO_SUCH_PEER = 1;
  /** The target is known but not connected to the relaying node. */
  public static final int ERR_NOT_CONNECTED = 2;
  /** The target does not support the extension. */
  public static final int ERR_NO_SUPPORT = 3;
  /** The target is the peer that asked. */
  public static final int ERR_NO_SELF = 4;

  /**
   * Write the message.
   *
   * @return the bytes
   */
  public byte[] encode() {
    byte[] ip = address.getAddress().getAddress();
    return ByteBuffer.allocate(2 + ip.length + 2 + 4).put((byte) type).put((byte) (ip.length == 4 ? 0 : 1)).put(ip)
        .putShort((short) address.getPort()).putInt(errorCode).array();
  }

  /**
   * Read a message from the network.
   *
   * @param data the bytes
   * @return the message, or empty if it is malformed
   */
  public static Optional<HolepunchMessage> decode(byte[] data) {
    if (data == null || data.length < 2) {
      return Optional.empty();
    }
    ByteBuffer in = ByteBuffer.wrap(data);
    int type = in.get() & 0xff;
    int family = in.get() & 0xff;
    int length = family == 0 ? 4 : family == 1 ? 16 : -1;
    if (type > ERROR || length < 0 || in.remaining() != length + 2 + 4) {
      return Optional.empty();
    }
    byte[] ip = new byte[length];
    in.get(ip);
    int port = in.getShort() & 0xffff;
    int error = in.getInt();
    try {
      return Optional.of(new HolepunchMessage(type, new InetSocketAddress(InetAddress.getByAddress(ip), port), error));
    } catch (UnknownHostException e) {
      return Optional.empty();
    }
  }
}
