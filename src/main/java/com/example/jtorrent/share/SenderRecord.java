package com.example.jtorrent.share;

import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.BencodeParser;
import java.util.List;

/**
 * What a sender publishes in the DHT under its NodeId: the relays it can currently be reached through and its address
 * candidates. At most 1000 bytes encoded (the BEP 44 limit); everything read from the DHT is checked.
 *
 * @param relays relay addresses (tcp://, ws://, wss:// or https://), the home relay first
 * @param addresses address candidates as host:port
 */
public record SenderRecord(List<String> relays, List<String> addresses) {

  private static final int MAX_ENCODED = 1000;
  private static final java.util.regex.Pattern USABLE_ADDRESS = java.util.regex.Pattern.compile(
      "(?:\\d{1,3}(?:\\.\\d{1,3}){3}|\\[[0-9a-fA-F:.]{2,45}\\]):\\d{1,5}");

  public static final int MAX_RELAYS = 4;
  public static final int MAX_ADDRESSES = 8;
  public static final int MAX_RELAY_LENGTH = 120;
  public static final int MAX_ADDRESS_LENGTH = 45;

  /**
   * The bencoded form.
   *
   * @return at most 1000 bytes
   * @throws IllegalArgumentException if the record has too many or too long entries
   */
  public byte[] encode() {
    if (relays.size() > MAX_RELAYS || addresses.size() > MAX_ADDRESSES) {
      throw new IllegalArgumentException("A sender record holds at most " + MAX_RELAYS + " relays and "
          + MAX_ADDRESSES + " addresses");
    }
    java.util.Map<String, Object> map = new java.util.HashMap<>();
    map.put("v", 1L);
    map.put("r", toBytes(relays, MAX_RELAY_LENGTH));
    map.put("a", toBytes(addresses, MAX_ADDRESS_LENGTH));
    try {
      byte[] encoded = BencodeParser.encode(map);
      if (encoded.length > MAX_ENCODED) {
        throw new IllegalArgumentException("The sender record is " + encoded.length + " bytes; the limit is "
            + MAX_ENCODED);
      }
      return encoded;
    } catch (BencodeException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
  }

  private static List<byte[]> toBytes(List<String> entries, int maxLength) {
    List<byte[]> result = new java.util.ArrayList<>();
    for (String entry : entries) {
      if (entry.length() > maxLength) {
        throw new IllegalArgumentException("An entry of the sender record is longer than " + maxLength);
      }
      result.add(entry.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    return result;
  }

  /**
   * Read a record from the bytes of a DHT item. Anything that is not a well-formed record is refused; entries that
   * are not usable addresses are dropped.
   *
   * @param bytes the item's value
   * @return the record
   * @throws IllegalArgumentException if the bytes are not a record
   */
  public static SenderRecord decode(byte[] bytes) {
    if (bytes.length == 0 || bytes.length > MAX_ENCODED) {
      throw new IllegalArgumentException("Not a sender record: " + bytes.length + " bytes");
    }
    Object parsed;
    try {
      parsed = new BencodeParser(bytes).parse();
    } catch (BencodeException | RuntimeException e) {
      throw new IllegalArgumentException("Not a sender record: " + e.getMessage(), e);
    }
    if (!(parsed instanceof java.util.Map<?, ?> map) || !(map.get("v") instanceof Long version) || version != 1) {
      throw new IllegalArgumentException("Not a sender record of a version this program reads");
    }
    List<String> relays = new java.util.ArrayList<>();
    for (String entry : strings(map.get("r"))) {
      if (relays.size() < MAX_RELAYS && usableRelay(entry)) {
        relays.add(entry);
      }
    }
    List<String> addresses = new java.util.ArrayList<>();
    for (String entry : strings(map.get("a"))) {
      if (addresses.size() < MAX_ADDRESSES && USABLE_ADDRESS.matcher(entry).matches() && portOk(entry)) {
        addresses.add(entry);
      }
    }
    return new SenderRecord(List.copyOf(relays), List.copyOf(addresses));
  }

  private static List<String> strings(Object list) {
    if (list == null) {
      return List.of();
    }
    if (!(list instanceof List<?> items)) {
      throw new IllegalArgumentException("A list of the sender record is not a list");
    }
    List<String> result = new java.util.ArrayList<>();
    for (Object item : items) {
      if (!(item instanceof byte[] text)) {
        throw new IllegalArgumentException("An entry of the sender record is not text");
      }
      result.add(new String(text, java.nio.charset.StandardCharsets.UTF_8));
    }
    return result;
  }

  private static boolean usableRelay(String entry) {
    if (entry.length() > MAX_RELAY_LENGTH) {
      return false;
    }
    try {
      com.example.jtorrent.relay.RelayEndpoint.parse(entry);
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private static boolean portOk(String address) {
    int port = Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
    return port >= 1 && port <= 65535;
  }
}
