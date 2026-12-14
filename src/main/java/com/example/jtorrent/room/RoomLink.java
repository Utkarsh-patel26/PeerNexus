package com.example.jtorrent.room;

import com.example.jtorrent.util.Base32;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * An invitation to a room: the room's id, the node that hosts it, the relays to reach that node through and the room key.
 * Written in two forms: {@code peernexus://room/<id>?n=...&r=...&k=...} and
 * {@code https://<relay>/r/<id>#n=...&r=...&k=...}. In the https form the parameters are in the fragment, which a
 * browser never sends to the relay, so the relay that serves the page does not learn the key.
 *
 * <p>
 * Every byte of a link is untrusted: lengths and characters are checked, relays must be plain http(s) URLs without
 * credentials.
 */
public final class RoomLink {

  public static final int MAX_LINK_LENGTH = 2048;
  public static final int MAX_RELAYS = 4;
  public static final int MAX_NAME_BYTES = 60;
  public static final int ID_BYTES = 16;
  public static final int KEY_BYTES = 32;

  private static final String PEERNEXUS_PREFIX = "peernexus://room/";

  private final byte[] roomId;
  private final byte[] hostNodeId;
  private final List<URI> relays;
  private final byte[] key;
  private final String name;

  private RoomLink(byte[] roomId, byte[] hostNodeId, List<URI> relays, byte[] key, String name) {
    this.roomId = roomId;
    this.hostNodeId = hostNodeId;
    this.relays = relays;
    this.key = key;
    this.name = name;
  }

  /**
   * Describe a room.
   *
   * @param roomId 16 bytes
   * @param hostNodeId the host's 32-byte NodeId
   * @param relays relays the host is registered at (at most 4)
   * @param key the 32-byte room key
   * @param name display name, or null
   * @return the link
   * @throws RoomLinkException if a part is malformed
   */
  public static RoomLink of(byte[] roomId, byte[] hostNodeId, List<URI> relays, byte[] key, String name) {
    if (roomId == null || roomId.length != ID_BYTES) {
      throw new RoomLinkException("The room id must be " + ID_BYTES + " bytes");
    }
    if (hostNodeId == null || hostNodeId.length != 32) {
      throw new RoomLinkException("The host's NodeId must be 32 bytes");
    }
    if (key == null || key.length != KEY_BYTES) {
      throw new RoomLinkException("The room key must be " + KEY_BYTES + " bytes");
    }
    if (relays.isEmpty()) {
      throw new RoomLinkException("A room link needs at least one relay to reach the host through");
    }
    if (relays.size() > MAX_RELAYS) {
      throw new RoomLinkException("Too many relays (at most " + MAX_RELAYS + ")");
    }
    List<URI> checked = new ArrayList<>();
    for (URI relay : relays) {
      checked.add(checkRelay(relay));
    }
    if (name != null) {
      checkName(name);
    }
    return new RoomLink(roomId.clone(), hostNodeId.clone(), List.copyOf(checked), key.clone(), name);
  }

  /** @return the room id */
  public byte[] roomId() {
    return roomId.clone();
  }

  /** @return the NodeId of the host named in the link */
  public byte[] hostNodeId() {
    return hostNodeId.clone();
  }

  /** @return the relays to reach the host through */
  public List<URI> relays() {
    return relays;
  }

  /** @return the room key */
  public byte[] key() {
    return key.clone();
  }

  /** @return the room's display name, or null */
  public String name() {
    return name;
  }

  /** @return the room id as text, as it is written in links */
  public String idText() {
    return Base32.encode(roomId);
  }

  private String parameters() {
    StringBuilder out = new StringBuilder("n=").append(Base32.encode(hostNodeId));
    for (URI relay : relays) {
      out.append("&r=").append(encode(relay.toString()));
    }
    out.append("&k=").append(Base32.encode(key));
    if (name != null) {
      out.append("&dn=").append(encode(name));
    }
    return out.toString();
  }

  /**
   * The link to paste into PeerNexus.
   *
   * @return {@code peernexus://room/...}
   */
  public String peerNexus() {
    return PEERNEXUS_PREFIX + idText() + "?" + parameters();
  }

  /**
   * The link to send to someone who has a browser: the page of the first relay.
   *
   * @return {@code https://<relay>/r/...#...}
   */
  public String https() {
    URI relay = relays.get(0);
    String base = relay.toString().replaceAll("/+$", "");
    if (base.startsWith("http://")) {
      base = "https://" + base.substring("http://".length());
    }
    return base + "/r/" + idText() + "#" + parameters();
  }

  /**
   * Whether a text is meant as a room link.
   *
   * @param text what the user typed or pasted
   * @return true for a peernexus://room/ link or an https link with /r/ in its path
   */
  public static boolean isRoomLink(String text) {
    String lower = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
    return lower.startsWith(PEERNEXUS_PREFIX) || lower.startsWith("https://") && lower.contains("/r/");
  }

  /**
   * Parse a link in either form.
   *
   * @param text what the user pasted
   * @return the link
   * @throws RoomLinkException if it is malformed
   */
  public static RoomLink parse(String text) {
    String link = text == null ? "" : text.strip();
    if (link.isEmpty()) {
      throw new RoomLinkException("The link is empty");
    }
    if (link.length() > MAX_LINK_LENGTH) {
      throw new RoomLinkException("The link is too long (more than " + MAX_LINK_LENGTH + " characters)");
    }
    for (int i = 0; i < link.length(); i++) {
      char c = link.charAt(i);
      if (Character.isWhitespace(c) || Character.isISOControl(c)) {
        throw new RoomLinkException("The link contains whitespace or a control character; copy it again whole");
      }
    }
    String lower = link.toLowerCase(Locale.ROOT);
    if (lower.startsWith(PEERNEXUS_PREFIX)) {
      String rest = link.substring(PEERNEXUS_PREFIX.length());
      int query = rest.indexOf('?');
      return build(query < 0 ? rest : rest.substring(0, query), query < 0 ? "" : rest.substring(query + 1));
    }
    if (lower.startsWith("https://")) {
      String rest = link.substring("https://".length());
      int slash = rest.indexOf('/');
      if (slash > 0 && rest.substring(0, slash).indexOf('@') < 0
          && rest.substring(slash).toLowerCase(Locale.ROOT).startsWith("/r/")) {
        String afterPath = rest.substring(slash + 3);
        int hash = afterPath.indexOf('#');
        if (hash < 0) {
          throw new RoomLinkException("The link has no key: copy it whole, including the part after #");
        }
        return build(afterPath.substring(0, hash), afterPath.substring(hash + 1));
      }
      throw new RoomLinkException("This is not a room link (expected https://<relay>/r/<room>#...)");
    }
    throw new RoomLinkException("This is not a room link (it should start with peernexus://room/)");
  }

  private static RoomLink build(String idText, String parameters) {
    if (idText.contains("/")) {
      throw new RoomLinkException("This is not a room link (unexpected path after the room id)");
    }
    byte[] id = decode(idText, ID_BYTES, "The room id");
    String node = null;
    String key = null;
    String name = null;
    List<URI> relays = new ArrayList<>();
    for (String pair : parameters.isEmpty() ? new String[0] : parameters.split("&")) {
      int equals = pair.indexOf('=');
      if (equals <= 0) {
        throw new RoomLinkException("The link has a parameter without a value");
      }
      String keyName = pair.substring(0, equals);
      String value = decodeText(pair.substring(equals + 1));
      switch (keyName) {
        case "n" -> node = single(node, value, "n");
        case "k" -> key = single(key, value, "k");
        case "dn" -> name = single(name, value, "dn");
        case "r" -> relays.add(relay(value));
        default -> {
          // an unknown parameter is ignored, so that newer links still open
        }
      }
    }
    if (node == null) {
      throw new RoomLinkException("The link has no host (n=)");
    }
    if (key == null) {
      throw new RoomLinkException("The link has no room key (k=)");
    }
    return of(id, decode(node, 32, "The host's NodeId"), relays, decode(key, KEY_BYTES, "The room key"), name);
  }

  private static String single(String current, String value, String name) {
    if (current != null) {
      throw new RoomLinkException("The link has the parameter " + name + " twice");
    }
    return value;
  }

  private static URI relay(String text) {
    try {
      return new URI(text);
    } catch (URISyntaxException e) {
      throw new RoomLinkException("A relay address is not a valid URL");
    }
  }

  private static URI checkRelay(URI relay) {
    String scheme = relay.getScheme() == null ? "" : relay.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https")) {
      throw new RoomLinkException("A relay must be an http or https URL, not '" + scheme + "'");
    }
    if (relay.getHost() == null || relay.getHost().isEmpty()) {
      throw new RoomLinkException("A relay URL has no host");
    }
    if (relay.getUserInfo() != null) {
      throw new RoomLinkException("A relay URL must not contain a user name or password");
    }
    if (relay.toString().length() > 255) {
      throw new RoomLinkException("A relay URL is too long");
    }
    return relay;
  }

  private static void checkName(String name) {
    if (name.isBlank() || name.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) {
      throw new RoomLinkException("The room name must be 1 to " + MAX_NAME_BYTES + " bytes");
    }
    for (int i = 0; i < name.length(); i++) {
      if (Character.isISOControl(name.charAt(i))) {
        throw new RoomLinkException("The room name has a control character");
      }
    }
  }

  private static byte[] decode(String text, int length, String what) {
    byte[] out;
    try {
      out = Base32.decode(text);
    } catch (IllegalArgumentException e) {
      throw new RoomLinkException(what + " is not valid base32");
    }
    if (out.length != length) {
      throw new RoomLinkException(what + " must be " + length + " bytes");
    }
    return out;
  }

  private static String encode(String text) {
    return java.net.URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static String decodeText(String text) {
    try {
      return java.net.URLDecoder.decode(text, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      throw new RoomLinkException("The link has a broken % escape");
    }
  }
}
