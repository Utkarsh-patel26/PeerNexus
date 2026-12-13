package com.example.jtorrent.discovery;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * A BEP 14 Local Service Discovery announcement: "BT-SEARCH * HTTP/1.1" with the Host, Port, Infohash and cookie
 * headers, sent to the multicast group of the local network.
 *
 * @param port the TCP port the announcing peer listens on
 * @param infoHashes the torrents it announces (20 bytes each, at most {@link #MAX_HASHES})
 * @param cookie a random token that lets a node recognise and drop its own announcements
 */
public record LsdMessage(int port, List<byte[]> infoHashes, String cookie) {

  /** The IPv4 multicast group and port of BEP 14. */
  public static final String IPV4_HOST = "239.192.152.143:6771";
  /** The IPv6 multicast group and port of BEP 14. */
  public static final String IPV6_HOST = "[ff15::efc0:988f]:6771";
  /** The largest datagram read or written. */
  public static final int MAX_SIZE = 1400;
  /** The most info hashes in one announcement. */
  public static final int MAX_HASHES = 16;

  /**
   * Write the announcement.
   *
   * @param host the Host header: {@link #IPV4_HOST} or {@link #IPV6_HOST}
   * @return the datagram's bytes
   */
  public byte[] encode(String host) {
    if (infoHashes.isEmpty() || infoHashes.size() > MAX_HASHES) {
      throw new IllegalArgumentException("An announcement carries 1 to " + MAX_HASHES + " info hashes");
    }
    StringBuilder text = new StringBuilder("BT-SEARCH * HTTP/1.1\r\n");
    text.append("Host: ").append(host).append("\r\n");
    text.append("Port: ").append(port).append("\r\n");
    for (byte[] hash : infoHashes) {
      text.append("Infohash: ").append(HexFormat.of().formatHex(hash)).append("\r\n");
    }
    if (!cookie.isEmpty()) {
      text.append("cookie: ").append(cookie).append("\r\n");
    }
    text.append("\r\n\r\n");
    return text.toString().getBytes(StandardCharsets.ISO_8859_1);
  }

  /**
   * Read an announcement from a datagram. Anything that is not a well-formed announcement gives empty.
   *
   * @param data the datagram buffer
   * @param length how many bytes of it were received
   * @return the announcement
   */
  public static Optional<LsdMessage> parse(byte[] data, int length) {
    if (length <= 0 || length > MAX_SIZE || length > data.length) {
      return Optional.empty();
    }
    String[] lines = new String(data, 0, length, StandardCharsets.ISO_8859_1).split("\r\n");
    if (!lines[0].equals("BT-SEARCH * HTTP/1.1")) {
      return Optional.empty();
    }
    int port = -1;
    String cookie = "";
    List<byte[]> hashes = new ArrayList<>();
    for (int i = 1; i < lines.length; i++) {
      int colon = lines[i].indexOf(':');
      if (colon <= 0) {
        continue;
      }
      String name = lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
      String value = lines[i].substring(colon + 1).trim();
      switch (name) {
        case "port" -> {
          if (!value.matches("\\d{1,5}")) {
            return Optional.empty();
          }
          port = Integer.parseInt(value);
        }
        case "infohash" -> {
          if (!HASH.matcher(value).matches()) {
            return Optional.empty();
          }
          if (hashes.size() < MAX_HASHES) {
            hashes.add(HexFormat.of().parseHex(value.toLowerCase(Locale.ROOT)));
          }
        }
        case "cookie" -> cookie = value.length() > 64 ? value.substring(0, 64) : value;
        default -> {
          // Host and anything else: not needed
        }
      }
    }
    if (port < 1 || port > 65535 || hashes.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new LsdMessage(port, List.copyOf(hashes), cookie));
  }

  private static final java.util.regex.Pattern HASH = java.util.regex.Pattern.compile("[0-9a-fA-F]{40}");
}
