package com.example.jtorrent.share;

import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.util.Base32;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Everything a recipient needs to find and verify a share: the info hash, the sender's NodeId, relays and direct
 * addresses to reach them, and the name and size to show. Built and parsed in three forms: the
 * {@code peernexus://s/...} link, the same payload behind {@code https://relay/s/...}, and a plain magnet link for other
 * BitTorrent clients.
 *
 * <p>
 * Every byte of a link is untrusted: lengths, counts and characters are checked, relay URLs must be plain http(s) with no
 * credentials, and addresses must be IP literals (a host name would make the recipient do a DNS lookup for whoever wrote
 * the link).
 */
public final class ShareLink {

  public static final int MAX_LINK_LENGTH = 4096;
  public static final int MAX_RELAYS = 4;
  public static final int MAX_ADDRESSES = 16;
  public static final int MAX_NAME_BYTES = 255;
  public static final int MAX_PARAMETERS = 32;
  public static final int MAX_RELAY_LENGTH = 255;
  public static final long MAX_SIZE = 1L << 50;

  private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3}):(\\d{1,5})");
  private static final Pattern IPV6 = Pattern.compile("\\[([0-9a-fA-F:.]{2,45})\\]:(\\d{1,5})");
  private static final String PEERNEXUS_PREFIX = "peernexus://s/";
  private static final int HASH_BASE32_LENGTH = 32;

  private final byte[] infoHash;
  private final byte[] nodeId;
  private final List<URI> relays;
  private final List<String> addresses;
  private final String name;
  private final long size;
  private final byte[] contentKey;

  private ShareLink(byte[] infoHash, byte[] nodeId, List<URI> relays, List<String> addresses, String name, long size,
      byte[] contentKey) {
    this.infoHash = infoHash;
    this.nodeId = nodeId;
    this.relays = relays;
    this.addresses = addresses;
    this.name = name;
    this.size = size;
    this.contentKey = contentKey;
  }

  /**
   * Describe a share.
   *
   * @param infoHash 20 bytes
   * @param nodeId the sender's 32-byte NodeId, or null for a link that only has direct addresses (a magnet)
   * @param relays http(s) URLs of relays the sender is registered at
   * @param addresses IP literal and port candidates: {@code 203.0.113.5:6881} or {@code [2001:db8::1]:6881}
   * @param name display name, or null
   * @param size total bytes, or -1 if unknown
   * @param contentKey the 32-byte key of a private share, or null
   * @return the link
   * @throws ShareLinkException if a part is malformed or over a limit
   */
  public static ShareLink of(byte[] infoHash, byte[] nodeId, List<URI> relays, List<String> addresses, String name,
      long size, byte[] contentKey) {
    if (infoHash == null || infoHash.length != 20) {
      throw new ShareLinkException("The info hash must be 20 bytes");
    }
    if (nodeId != null && nodeId.length != 32) {
      throw new ShareLinkException("The NodeId must be 32 bytes");
    }
    if (contentKey != null && contentKey.length != 32) {
      throw new ShareLinkException("The content key must be 32 bytes");
    }
    if (relays.size() > MAX_RELAYS) {
      throw new ShareLinkException("Too many relays (at most " + MAX_RELAYS + ")");
    }
    if (addresses.size() > MAX_ADDRESSES) {
      throw new ShareLinkException("Too many addresses (at most " + MAX_ADDRESSES + ")");
    }
    List<URI> checkedRelays = new ArrayList<>();
    for (URI relay : relays) {
      checkedRelays.add(checkRelay(relay));
    }
    List<String> checkedAddresses = new ArrayList<>();
    for (String address : addresses) {
      checkedAddresses.add(checkAddress(address));
    }
    if (name != null) {
      checkName(name);
    }
    if (size < -1 || size > MAX_SIZE) {
      throw new ShareLinkException("The size must be between 0 and " + MAX_SIZE + " bytes");
    }
    return new ShareLink(infoHash.clone(), nodeId == null ? null : nodeId.clone(), List.copyOf(checkedRelays),
        List.copyOf(checkedAddresses), name, size, contentKey == null ? null : contentKey.clone());
  }

  /**
   * The link for a share made here.
   *
   * @param share the share
   * @param identity this node
   * @param relays the relays this node is registered at
   * @param addresses direct address candidates
   * @return the link
   */
  public static ShareLink forShare(Share share, NodeIdentity identity, List<URI> relays, List<String> addresses) {
    byte[] hash = new byte[20];
    for (int i = 0; i < 20; i++) {
      hash[i] = (byte) Integer.parseInt(share.infoHash().substring(2 * i, 2 * i + 2), 16);
    }
    return of(hash, identity.nodeId(), relays, addresses, displayName(share.root().getFileName().toString()),
        share.totalBytes(), share.contentKey());
  }

  /** A file name as a display name: control characters replaced, cut to the limit on a character boundary. */
  private static String displayName(String fileName) {
    StringBuilder out = new StringBuilder();
    int bytes = 0;
    for (int i = 0; i < fileName.length();) {
      int cp = fileName.codePointAt(i);
      i += Character.charCount(cp);
      String piece = Character.isISOControl(cp) ? "_" : new String(Character.toChars(cp));
      int length = piece.getBytes(StandardCharsets.UTF_8).length;
      if (bytes + length > MAX_NAME_BYTES) {
        break;
      }
      out.append(piece);
      bytes += length;
    }
    return out.toString();
  }

  /**
   * Whether a text is meant as a share link (a peernexus:// or https:// link), as opposed to a path, a .torrent or a
   * plain magnet; a text that is meant as one but is broken is reported by {@link #parse}.
   *
   * @param text what the user typed or dropped
   * @return true for peernexus:// and https:// texts
   */
  public static boolean isShareLink(String text) {
    String lower = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
    return lower.startsWith("peernexus://") || lower.startsWith("https://");
  }

  /**
   * Parse a link in any of the three forms.
   *
   * @param text what the user pasted or clicked
   * @return the link
   * @throws ShareLinkException if it is malformed or over a limit
   */
  public static ShareLink parse(String text) {
    String link = text == null ? "" : text.strip();
    if (link.isEmpty()) {
      throw new ShareLinkException("The link is empty");
    }
    if (link.length() > MAX_LINK_LENGTH) {
      throw new ShareLinkException("The link is too long (more than " + MAX_LINK_LENGTH + " characters)");
    }
    for (int i = 0; i < link.length(); i++) {
      char c = link.charAt(i);
      if (Character.isWhitespace(c) || Character.isISOControl(c)) {
        throw new ShareLinkException("The link contains whitespace or a control character; copy it again whole");
      }
    }
    String lower = link.toLowerCase(Locale.ROOT);
    if (lower.startsWith(PEERNEXUS_PREFIX)) {
      return parseShare(link.substring(PEERNEXUS_PREFIX.length()));
    }
    if (lower.startsWith("https://")) {
      String rest = link.substring("https://".length());
      int slash = rest.indexOf('/');
      if (slash > 0 && rest.substring(0, slash).indexOf('@') < 0 && rest.substring(slash).toLowerCase(Locale.ROOT)
          .startsWith("/s/")) {
        return parseShare(rest.substring(slash + 3));
      }
      throw new ShareLinkException("This is not a share link (expected https://<relay>/s/<share>)");
    }
    if (lower.startsWith("magnet:?")) {
      return parseMagnet(link.substring("magnet:?".length()));
    }
    throw new ShareLinkException("This is not a share link (it should start with peernexus://s/ or magnet:?)");
  }

  private static ShareLink parseShare(String afterPrefix) {
    int query = afterPrefix.indexOf('?');
    String hashText = query < 0 ? afterPrefix : afterPrefix.substring(0, query);
    String params = query < 0 ? "" : afterPrefix.substring(query + 1);
    if (hashText.contains("/")) {
      throw new ShareLinkException("This is not a share link (unexpected path after the share id)");
    }
    byte[] hash = decodeInfoHash(hashText);
    Params parsed = Params.parse(params, false);
    byte[] node = null;
    String nodeText = parsed.single("n");
    if (nodeText == null) {
      throw new ShareLinkException("The link has no NodeId (n=): it cannot say who the sender is");
    }
    node = decodeFixed(nodeText, 32, "The NodeId");
    List<URI> relays = new ArrayList<>();
    for (String value : parsed.all("r")) {
      relays.add(checkRelay(parseRelayUri(value)));
    }
    String key = parsed.single("k");
    return of(hash, node, relays, parsed.all("a"), parsed.single("dn"), parseSize(parsed.single("xl")),
        key == null ? null : decodeFixed(key, 32, "The content key"));
  }

  private static ShareLink parseMagnet(String params) {
    Params parsed = Params.parse(params, true);
    byte[] hash = null;
    for (String xt : parsed.all("xt")) {
      if (xt.toLowerCase(Locale.ROOT).startsWith("urn:btih:")) {
        hash = decodeMagnetHash(xt.substring("urn:btih:".length()));
        break;
      }
    }
    if (hash == null) {
      throw new ShareLinkException("The magnet link has no info hash (xt=urn:btih:...)");
    }
    return of(hash, null, List.of(), parsed.all("x.pe"), parsed.firstOrNull("dn"), parseSize(parsed.firstOrNull("xl")),
        null);
  }

  private static byte[] decodeInfoHash(String text) {
    if (text.length() != HASH_BASE32_LENGTH) {
      throw new ShareLinkException("The info hash must be 32 base32 characters, not " + text.length());
    }
    try {
      return Base32.decode(text);
    } catch (IllegalArgumentException e) {
      throw new ShareLinkException("The info hash is not valid base32");
    }
  }

  private static byte[] decodeMagnetHash(String text) {
    try {
      if (text.length() == 40) {
        byte[] out = new byte[20];
        for (int i = 0; i < 20; i++) {
          int hi = Character.digit(text.charAt(2 * i), 16);
          int lo = Character.digit(text.charAt(2 * i + 1), 16);
          if (hi < 0 || lo < 0) {
            throw new IllegalArgumentException();
          }
          out[i] = (byte) (hi << 4 | lo);
        }
        return out;
      }
      if (text.length() == HASH_BASE32_LENGTH) {
        return Base32.decode(text);
      }
    } catch (IllegalArgumentException e) {
      // falls through to the message below
    }
    throw new ShareLinkException("The info hash must be 40 hex or 32 base32 characters");
  }

  private static byte[] decodeFixed(String text, int length, String what) {
    byte[] out;
    try {
      out = Base32.decode(text);
    } catch (IllegalArgumentException e) {
      throw new ShareLinkException(what + " is not valid base32");
    }
    if (out.length != length) {
      throw new ShareLinkException(what + " must be " + length + " bytes");
    }
    return out;
  }

  private static long parseSize(String text) {
    if (text == null) {
      return -1;
    }
    try {
      long value = Long.parseLong(text);
      if (value < 0 || value > MAX_SIZE) {
        throw new NumberFormatException();
      }
      return value;
    } catch (NumberFormatException e) {
      throw new ShareLinkException("The size (xl) must be a number of bytes from 0 to " + MAX_SIZE);
    }
  }

  private static URI parseRelayUri(String text) {
    try {
      return new URI(text);
    } catch (URISyntaxException e) {
      throw new ShareLinkException("A relay address is not a valid URL");
    }
  }

  private static URI checkRelay(URI relay) {
    String text = relay.toString();
    if (text.length() > MAX_RELAY_LENGTH) {
      throw new ShareLinkException("A relay URL is too long (more than " + MAX_RELAY_LENGTH + " characters)");
    }
    String scheme = relay.getScheme() == null ? "" : relay.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https")) {
      throw new ShareLinkException("A relay must be an http or https URL, not '" + scheme + "'");
    }
    if (relay.getHost() == null || relay.getHost().isEmpty()) {
      throw new ShareLinkException("A relay URL has no host");
    }
    if (relay.getUserInfo() != null) {
      throw new ShareLinkException("A relay URL must not contain a user name or password");
    }
    if (relay.getRawFragment() != null || relay.getRawQuery() != null) {
      throw new ShareLinkException("A relay URL must not have a query or fragment");
    }
    return relay;
  }

  private static String checkAddress(String address) {
    Matcher v4 = IPV4.matcher(address);
    String host;
    int port;
    if (v4.matches()) {
      for (int i = 1; i <= 4; i++) {
        if (Integer.parseInt(v4.group(i)) > 255) {
          throw badAddress(address);
        }
      }
      host = address.substring(0, address.lastIndexOf(':'));
      port = Integer.parseInt(v4.group(5));
    } else {
      Matcher v6 = IPV6.matcher(address);
      if (!v6.matches()) {
        throw badAddress(address);
      }
      host = v6.group(1);
      port = Integer.parseInt(v6.group(2));
    }
    if (port < 1 || port > 65535) {
      throw badAddress(address);
    }
    try {
      // only digits, hex letters, colons and dots get here, so this is a literal and never asks DNS
      InetAddress ip = InetAddress.getByName(host);
      if (ip.isAnyLocalAddress() || ip.isMulticastAddress() || host.equals("255.255.255.255")) {
        throw badAddress(address);
      }
    } catch (java.net.UnknownHostException e) {
      throw badAddress(address);
    }
    return address;
  }

  private static ShareLinkException badAddress(String address) {
    String shown = address.length() > 60 ? address.substring(0, 60) + "..." : address;
    return new ShareLinkException("Not a usable address (an IP and a port 1-65535, no host names): " + shown);
  }

  private static void checkName(String name) {
    for (int i = 0; i < name.length(); i++) {
      if (Character.isISOControl(name.charAt(i))) {
        throw new ShareLinkException("The name contains a control character");
      }
    }
    if (name.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) {
      throw new ShareLinkException("The name is too long (more than " + MAX_NAME_BYTES + " bytes)");
    }
  }

  /** The decoded query parameters of a link. */
  private static final class Params {
    private final List<String[]> pairs = new ArrayList<>();

    static Params parse(String query, boolean plusIsSpace) {
      Params params = new Params();
      for (String part : query.split("&")) {
        if (part.isEmpty()) {
          continue;
        }
        if (params.pairs.size() >= MAX_PARAMETERS) {
          throw new ShareLinkException("The link has too many parameters (more than " + MAX_PARAMETERS + ")");
        }
        int eq = part.indexOf('=');
        String key = eq < 0 ? part : part.substring(0, eq);
        String raw = eq < 0 ? "" : part.substring(eq + 1);
        boolean known = switch (key) {
          case "n", "r", "a", "dn", "xl", "k", "xt", "x.pe" -> true;
          default -> false;
        };
        params.pairs.add(new String[] {key, known ? decode(raw, plusIsSpace) : raw});
      }
      return params;
    }

    List<String> all(String key) {
      List<String> out = new ArrayList<>();
      for (String[] pair : pairs) {
        if (pair[0].equals(key)) {
          out.add(pair[1]);
        }
      }
      return out;
    }

    String firstOrNull(String key) {
      List<String> values = all(key);
      return values.isEmpty() ? null : values.get(0);
    }

    String single(String key) {
      List<String> values = all(key);
      if (values.size() > 1) {
        throw new ShareLinkException("The parameter '" + key + "' is given more than once");
      }
      return values.isEmpty() ? null : values.get(0);
    }
  }

  /** Strict percent-decoding: a bad escape or bytes that are not UTF-8 is an error, never a guess. */
  private static String decode(String raw, boolean plusIsSpace) {
    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(raw.length());
    for (int i = 0; i < raw.length(); i++) {
      char c = raw.charAt(i);
      if (c == '%') {
        if (i + 2 >= raw.length()) {
          throw new ShareLinkException("Bad percent-encoding in the link (a % without two hex digits)");
        }
        int hi = Character.digit(raw.charAt(i + 1), 16);
        int lo = Character.digit(raw.charAt(i + 2), 16);
        if (hi < 0 || lo < 0) {
          throw new ShareLinkException("Bad percent-encoding in the link (a % without two hex digits)");
        }
        bytes.write(hi << 4 | lo);
        i += 2;
      } else if (c == '+' && plusIsSpace) {
        bytes.write(' ');
      } else if (c < 0x80) {
        bytes.write(c);
      } else {
        byte[] encoded = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
        bytes.write(encoded, 0, encoded.length);
      }
    }
    try {
      return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
    } catch (CharacterCodingException e) {
      throw new ShareLinkException("Bad percent-encoding in the link (the bytes are not valid UTF-8)");
    }
  }

  private static String encode(String value) {
    StringBuilder out = new StringBuilder();
    for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
      int c = b & 0xFF;
      if (c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '.' || c == '_'
          || c == '~') {
        out.append((char) c);
      } else {
        out.append('%').append("0123456789ABCDEF".charAt(c >> 4)).append("0123456789ABCDEF".charAt(c & 15));
      }
    }
    return out.toString();
  }

  public byte[] infoHash() {
    return infoHash.clone();
  }

  /** The sender's NodeId, or null for a magnet. */
  public byte[] nodeId() {
    return nodeId == null ? null : nodeId.clone();
  }

  public List<URI> relays() {
    return relays;
  }

  public List<String> addresses() {
    return addresses;
  }

  /** The direct addresses as socket addresses; they are IP literals, so no name lookup happens. */
  public List<java.net.InetSocketAddress> socketAddresses() {
    List<java.net.InetSocketAddress> out = new ArrayList<>();
    for (String address : addresses) {
      int colon = address.lastIndexOf(':');
      String host = address.substring(0, colon);
      if (host.startsWith("[")) {
        host = host.substring(1, host.length() - 1);
      }
      try {
        out.add(new java.net.InetSocketAddress(InetAddress.getByName(host), Integer.parseInt(address.substring(colon + 1))));
      } catch (java.net.UnknownHostException e) {
        throw new ShareLinkException("Not a usable address: " + address);
      }
    }
    return out;
  }

  /** The display name, or null. */
  public String name() {
    return name;
  }

  /** The total size in bytes, or -1 if the link does not say. */
  public long size() {
    return size;
  }

  /** The key of a private share, or null. */
  public byte[] contentKey() {
    return contentKey == null ? null : contentKey.clone();
  }

  /** The info hash as 40 lower-case hex characters. */
  public String infoHashHex() {
    StringBuilder out = new StringBuilder(40);
    for (byte b : infoHash) {
      out.append(String.format("%02x", b));
    }
    return out.toString();
  }

  private String payload() {
    if (nodeId == null) {
      throw new ShareLinkException("This link has no NodeId, so it cannot be written as a PeerNexus link");
    }
    StringBuilder out = new StringBuilder(Base32.encode(infoHash)).append("?n=").append(Base32.encode(nodeId));
    for (URI relay : relays) {
      out.append("&r=").append(encode(relay.toString()));
    }
    for (String address : addresses) {
      out.append("&a=").append(encode(address));
    }
    if (name != null) {
      out.append("&dn=").append(encode(name));
    }
    if (size >= 0) {
      out.append("&xl=").append(size);
    }
    if (contentKey != null) {
      out.append("&k=").append(Base32.encode(contentKey));
    }
    return out.toString();
  }

  /** The {@code peernexus://s/...} form. */
  public String toPeerNexusUri() {
    return PEERNEXUS_PREFIX + payload();
  }

  /**
   * The same payload behind a web address, for places that do not make custom schemes clickable.
   *
   * @param relayBase the relay that serves the page (http or https)
   * @return the link
   */
  public String toHttpsUri(URI relayBase) {
    URI base = checkRelay(relayBase);
    String scheme = base.getScheme().toLowerCase(Locale.ROOT);
    String authority = base.getRawAuthority();
    return scheme + "://" + authority + "/s/" + payload();
  }

  /**
   * A magnet link other BitTorrent clients understand (direct addresses only).
   *
   * @return the magnet
   * @throws IllegalStateException for a private share, which has no magnet form
   */
  public String toMagnetUri() {
    if (contentKey != null) {
      throw new IllegalStateException("A private share has no magnet form: other clients cannot read it");
    }
    StringBuilder out = new StringBuilder("magnet:?xt=urn:btih:").append(infoHashHex());
    if (name != null) {
      out.append("&dn=").append(encode(name));
    }
    if (size >= 0) {
      out.append("&xl=").append(size);
    }
    for (String address : addresses) {
      out.append("&x.pe=").append(encode(address));
    }
    return out.toString();
  }
}
