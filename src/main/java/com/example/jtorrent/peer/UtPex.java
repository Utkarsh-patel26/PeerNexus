package com.example.jtorrent.peer;

import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.BencodeParser;
import java.io.ByteArrayOutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The ut_pex message of the peer exchange extension (BEP 11): compact lists of peers added to and dropped from the
 * sender's connections since its last message, IPv4 (6 bytes per peer) in {@code added}, {@code added.f} and
 * {@code dropped}, IPv6 (18 bytes) in the same keys with a 6 suffix.
 */
public final class UtPex {

  /** Name of the extension in the extended handshake. */
  public static final String NAME = "ut_pex";

  /** A decoded peer exchange message; {@code addedFlags} has one entry per added peer (0 when not sent). */
  public record Message(List<InetSocketAddress> added, List<Integer> addedFlags, List<InetSocketAddress> dropped) {
  }

  private UtPex() {
  }

  /**
   * Build the payload of a ut_pex message.
   *
   * @param added peers to announce
   * @param addedFlags one flags byte per added peer (0x01 prefers encryption, 0x02 seed, 0x10 outgoing connection)
   * @param dropped peers no longer connected
   * @return bencoded dictionary
   * @throws BencodeException if encoding fails
   */
  public static byte[] encode(List<InetSocketAddress> added, List<Integer> addedFlags,
      List<InetSocketAddress> dropped) throws BencodeException {
    ByteArrayOutputStream v4 = new ByteArrayOutputStream();
    ByteArrayOutputStream v4Flags = new ByteArrayOutputStream();
    ByteArrayOutputStream v6 = new ByteArrayOutputStream();
    ByteArrayOutputStream v6Flags = new ByteArrayOutputStream();
    for (int i = 0; i < added.size(); i++) {
      boolean four = added.get(i).getAddress() instanceof Inet4Address;
      (four ? v4 : v6).writeBytes(compact(added.get(i)));
      (four ? v4Flags : v6Flags).write(i < addedFlags.size() ? addedFlags.get(i) : 0);
    }
    ByteArrayOutputStream droppedV4 = new ByteArrayOutputStream();
    ByteArrayOutputStream droppedV6 = new ByteArrayOutputStream();
    for (InetSocketAddress peer : dropped) {
      (peer.getAddress() instanceof Inet4Address ? droppedV4 : droppedV6).writeBytes(compact(peer));
    }
    Map<String, Object> dictionary = new HashMap<>();
    dictionary.put("added", v4.toByteArray());
    dictionary.put("added.f", v4Flags.toByteArray());
    dictionary.put("dropped", droppedV4.toByteArray());
    if (v6.size() > 0) {
      dictionary.put("added6", v6.toByteArray());
      dictionary.put("added6.f", v6Flags.toByteArray());
    }
    if (droppedV6.size() > 0) {
      dictionary.put("dropped6", droppedV6.toByteArray());
    }
    return BencodeParser.encode(dictionary);
  }

  /**
   * Read a ut_pex payload from any client.
   *
   * @param payload bencoded dictionary
   * @return the peers and flags
   * @throws BencodeException if the payload is not bencoded
   * @throws IllegalArgumentException if it is not a dictionary or a compact list has a partial entry
   */
  @SuppressWarnings("unchecked")
  public static Message decode(byte[] payload) throws BencodeException {
    Object parsed = new BencodeParser(payload).parse();
    if (!(parsed instanceof Map)) {
      throw new IllegalArgumentException("A ut_pex message must be a dictionary");
    }
    Map<String, Object> dictionary = (Map<String, Object>) parsed;
    List<InetSocketAddress> added = new ArrayList<>();
    List<Integer> flags = new ArrayList<>();
    readPeers(dictionary, "added", 4, added, flags, bytes(dictionary, "added.f"));
    readPeers(dictionary, "added6", 16, added, flags, bytes(dictionary, "added6.f"));
    List<InetSocketAddress> dropped = new ArrayList<>();
    readPeers(dictionary, "dropped", 4, dropped, null, null);
    readPeers(dictionary, "dropped6", 16, dropped, null, null);
    return new Message(added, flags, dropped);
  }

  private static byte[] bytes(Map<String, Object> dictionary, String key) {
    return dictionary.get(key) instanceof byte[] value ? value : new byte[0];
  }

  private static void readPeers(Map<String, Object> dictionary, String key, int addressLength,
      List<InetSocketAddress> peers, List<Integer> flags, byte[] flagBytes) {
    byte[] compact = bytes(dictionary, key);
    int entry = addressLength + 2;
    if (compact.length % entry != 0) {
      throw new IllegalArgumentException(key + " has " + compact.length + " bytes, which is not a whole number of "
          + entry + "-byte entries");
    }
    for (int offset = 0, index = 0; offset < compact.length; offset += entry, index++) {
      int port = ((compact[offset + addressLength] & 0xFF) << 8) | (compact[offset + addressLength + 1] & 0xFF);
      if (port == 0) {
        continue;
      }
      try {
        byte[] address = java.util.Arrays.copyOfRange(compact, offset, offset + addressLength);
        peers.add(new InetSocketAddress(InetAddress.getByAddress(address), port));
        if (flags != null) {
          flags.add(index < flagBytes.length ? flagBytes[index] & 0xFF : 0);
        }
      } catch (UnknownHostException e) {
        // cannot happen for a 4 or 16 byte address
      }
    }
  }

  private static byte[] compact(InetSocketAddress peer) {
    byte[] address = peer.getAddress().getAddress();
    byte[] entry = java.util.Arrays.copyOf(address, address.length + 2);
    entry[address.length] = (byte) (peer.getPort() >> 8);
    entry[address.length + 1] = (byte) peer.getPort();
    return entry;
  }
}
