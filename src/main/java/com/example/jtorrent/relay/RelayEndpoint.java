package com.example.jtorrent.relay;

/**
 * Where a relay can be reached and over which transport.
 *
 * @param scheme tcp, ws or wss
 * @param host host name or address
 * @param port port
 * @param path the WebSocket path (empty for tcp)
 */
public record RelayEndpoint(String scheme, String host, int port, String path) {

  private static final int DEFAULT_TCP_PORT = 7700;

  /**
   * Parse a relay URL such as {@code tcp://relay.example:7700} or {@code wss://relay.example/relay}. The https:// and
   * http:// forms that share links carry mean the same relay over secure and plain WebSocket.
   *
   * @param text the URL
   * @return the endpoint
   * @throws IllegalArgumentException if it is not a usable relay URL
   */
  public static RelayEndpoint parse(String text) {
    if (text == null || text.isBlank()) {
      throw new IllegalArgumentException("A relay address is empty; use tcp://, ws:// or wss://host[:port]");
    }
    java.net.URI uri;
    try {
      uri = new java.net.URI(text.trim());
    } catch (java.net.URISyntaxException e) {
      throw new IllegalArgumentException("Not a relay address: " + text, e);
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
    scheme = switch (scheme) {
      case "https" -> "wss";
      case "http" -> "ws";
      default -> scheme;
    };
    if (!scheme.equals("tcp") && !scheme.equals("ws") && !scheme.equals("wss")) {
      throw new IllegalArgumentException("A relay address starts with tcp://, ws:// or wss://, not " + text);
    }
    String host = uri.getHost();
    if (host == null || host.isBlank()) {
      throw new IllegalArgumentException("A relay address needs a host: " + text);
    }
    if (host.startsWith("[") && host.endsWith("]")) {
      host = host.substring(1, host.length() - 1);
    }
    int port = uri.getPort();
    if (port == -1) {
      port = switch (scheme) {
        case "tcp" -> DEFAULT_TCP_PORT;
        case "ws" -> 80;
        default -> 443;
      };
    }
    if (port < 1 || port > 65535) {
      throw new IllegalArgumentException("The port of a relay address is 1-65535: " + text);
    }
    String path = scheme.equals("tcp") ? "" : uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/relay"
        : uri.getRawPath();
    return new RelayEndpoint(scheme, host, port, path);
  }

  /**
   * The form of this relay that goes into a share link.
   *
   * @return an http(s) address, or empty for a raw TCP relay, which a link cannot name
   */
  public java.util.Optional<java.net.URI> linkAddress() {
    if (!isWebSocket()) {
      return java.util.Optional.empty();
    }
    boolean secure = scheme.equals("wss");
    int standard = secure ? 443 : 80;
    String shownHost = host.contains(":") ? "[" + host + "]" : host;
    return java.util.Optional.of(java.net.URI.create((secure ? "https://" : "http://") + shownHost
        + (port == standard ? "" : ":" + port)));
  }

  /**
   * The address in the form that {@link #parse} reads back.
   *
   * @return for example {@code tcp://relay.example.org:7700} or {@code wss://relay.example.org:443/relay}
   */
  public String url() {
    String shownHost = host.contains(":") ? "[" + host + "]" : host;
    return scheme + "://" + shownHost + ":" + port + path;
  }

  public boolean isWebSocket() {
    return !scheme.equals("tcp");
  }

  /** The UDP port relays listen on unless set otherwise; a relay behind a web server proxy keeps it. */
  public static final int DEFAULT_UDP_PORT = 7700;

  /**
   * Where the relay answers UDP questions (what address a datagram came from): the same number as a raw TCP relay's
   * port, and the default for one that is reached through a web socket.
   *
   * @return the port
   */
  public int udpPort() {
    return scheme.equals("tcp") ? port : DEFAULT_UDP_PORT;
  }
}
