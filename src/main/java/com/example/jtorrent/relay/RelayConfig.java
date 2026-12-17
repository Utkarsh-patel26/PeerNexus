package com.example.jtorrent.relay;

/** Settings of a relay. Defaults suit a small VM; every limit can be turned off with zero. */
public final class RelayConfig {

  String bindAddress = "0.0.0.0";
  int tcpPort = 7700;
  int udpPort = 7700;
  int httpPort = 7701;
  long nodeBytesPerSecond = 25_000 * 125L; // 25 Mbit/s: enough for a video stream for a small private group
  long globalBytesPerSecond = 100_000 * 125L; // 100 Mbit/s in total
  long sessionByteCap = 4L * 1024 * 1024 * 1024;
  int maxSessionsPerNode = 16;
  int maxSessionsGlobal = 2000;
  long idleTimeoutMillis = 120_000;
  int registrationsPerIpPerMinute = 30;
  int connectsPerIpPerMinute = 60;
  int queueFrames = 64;
  long pendingConnectMillis = 15_000;
  int webSocketPort = -1;
  java.nio.file.Path tlsKeystore;
  String tlsKeystorePassword = "";
  boolean trustForwardedFor;
  String turnSecret = "";
  java.util.List<String> turnUrls = java.util.List.of();
  int turnTtlSeconds = 3600;
  String liveKitUrl = "";
  java.nio.file.Path guestDirectory;
  String liveKitKey = "";
  String liveKitSecret = "";
  int liveKitTtlSeconds = 600;

  public static RelayConfig defaults() {
    return new RelayConfig();
  }

  /**
   * Where the page that browsers open from a room link (https://relay/r/...) is, when it is not the one inside the jar.
   *
   * @param directory a folder with index.html and the files it loads, or null for the page in the jar
   * @return this
   */
  public RelayConfig guestDirectory(java.nio.file.Path directory) {
    this.guestDirectory = directory;
    return this;
  }

  /**
   * Tell the relay about a LiveKit server (a selective forwarding unit for calls with many people), so that it can hand
   * out tokens to join it.
   *
   * @param url the address that browsers connect to, for example {@code wss://sfu.example.org}
   * @param key the API key's name
   * @param secret the API key's secret (at least 32 characters)
   * @param ttlSeconds how long a token can be used to join
   * @return this
   */
  public RelayConfig liveKit(String url, String key, String secret, int ttlSeconds) {
    this.liveKitUrl = url;
    this.liveKitKey = key;
    this.liveKitSecret = secret;
    this.liveKitTtlSeconds = ttlSeconds;
    return this;
  }

  /**
   * Tell the relay about a TURN server (coturn with {@code use-auth-secret}), so that it can hand out credentials for it.
   *
   * @param secret the secret shared with the TURN server
   * @param urls the addresses of the TURN server, for example {@code turn:turn.example.org:3478}
   * @param ttlSeconds how long a credential works
   * @return this
   */
  public RelayConfig turn(String secret, java.util.List<String> urls, int ttlSeconds) {
    this.turnSecret = secret;
    this.turnUrls = java.util.List.copyOf(urls);
    this.turnTtlSeconds = ttlSeconds;
    return this;
  }

  public RelayConfig bindAddress(String value) {
    this.bindAddress = value;
    return this;
  }

  public RelayConfig ports(int tcp, int udp, int http) {
    this.tcpPort = tcp;
    this.udpPort = udp;
    this.httpPort = http;
    return this;
  }

  public RelayConfig bandwidth(long perNodeBytesPerSecond, long globalBytesPerSecond) {
    this.nodeBytesPerSecond = perNodeBytesPerSecond;
    this.globalBytesPerSecond = globalBytesPerSecond;
    return this;
  }

  public RelayConfig sessionByteCap(long bytes) {
    this.sessionByteCap = bytes;
    return this;
  }

  public RelayConfig sessions(int perNode, int global) {
    this.maxSessionsPerNode = perNode;
    this.maxSessionsGlobal = global;
    return this;
  }

  public RelayConfig idleTimeoutMillis(long millis) {
    this.idleTimeoutMillis = millis;
    return this;
  }

  public RelayConfig ipRates(int registrationsPerMinute, int connectsPerMinute) {
    this.registrationsPerIpPerMinute = registrationsPerMinute;
    this.connectsPerIpPerMinute = connectsPerMinute;
    return this;
  }

  public RelayConfig queueFrames(int frames) {
    this.queueFrames = frames;
    return this;
  }

  public RelayConfig pendingConnectMillis(long millis) {
    this.pendingConnectMillis = millis;
    return this;
  }

  /**
   * Also serve nodes over WebSocket, the transport that passes restrictive networks.
   *
   * @param port the port, 0 for any free one, negative for off
   * @param keystore a PKCS12 file with the certificate and key, or null to speak plain ws:// behind a TLS-terminating
   *     reverse proxy such as Caddy
   * @param password the keystore password
   * @return this
   */
  public RelayConfig webSocket(int port, java.nio.file.Path keystore, String password) {
    this.webSocketPort = port;
    this.tlsKeystore = keystore;
    this.tlsKeystorePassword = password == null ? "" : password;
    return this;
  }

  /**
   * Believe the X-Forwarded-For header of WebSocket upgrades. Only turn this on when the port can be reached through
   * your own reverse proxy alone; otherwise anybody could pick the address the rate limits are counted against.
   *
   * @param trust whether to believe it
   * @return this
   */
  public RelayConfig trustForwardedFor(boolean trust) {
    this.trustForwardedFor = trust;
    return this;
  }
}
