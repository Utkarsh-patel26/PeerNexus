package com.example.jtorrent.config;

import com.example.jtorrent.util.Json;
import com.example.jtorrent.util.JsonException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Configuration manager for JTorrent.
 * Supports JSON configuration files and command-line overrides.
 */
public class Config {

  private static final int DEFAULT_PORT = 6881;
  private static final int DEFAULT_MAX_PEERS = 200;
  private static final int DEFAULT_MAX_GLOBAL_PEERS = 500;
  private static final int DEFAULT_UPLOAD_SLOTS = 4;
  private static final long DEFAULT_MAX_UPLOAD_BPS = 0; // unlimited
  private static final long DEFAULT_MAX_DOWNLOAD_BPS = 0; // unlimited
  private static final String DEFAULT_DOWNLOAD_DIR = "./downloads";
  private static final String DEFAULT_STATE_DIR = "./state";
  private static final boolean DEFAULT_DHT_ENABLED = true;
  private static final boolean DEFAULT_PEX_ENABLED = true;
  private static final boolean DEFAULT_LSD_ENABLED = true;
  private static final int DEFAULT_DHT_PORT = 6881;
  /** How long a requested block may stay unanswered before it is asked for again. */
  public static final int DEFAULT_PIECE_TIMEOUT_MS = 15000;
  /** Block requests kept in flight to one peer. */
  public static final int DEFAULT_REQUEST_QUEUE_SIZE = 15;
  /** How long to wait for an outgoing peer connection to be established. */
  public static final int DEFAULT_CONNECTION_TIMEOUT_MS = 5000;
  private static final int DEFAULT_METADATA_CONNECT_TIMEOUT_MS = 15000;
  private static final int DEFAULT_METADATA_CONNECT_RETRIES = 3;
  private static final int DEFAULT_METADATA_PARALLEL_PEERS = 20;
  private static final int DEFAULT_METADATA_PIECE_TIMEOUT_MS = 10000;

  // Network settings
  private int port = DEFAULT_PORT;
  private int maxPeers = DEFAULT_MAX_PEERS;
  private int maxGlobalPeers = DEFAULT_MAX_GLOBAL_PEERS;
  private String listenAddress = "0.0.0.0";

  // Transfer settings
  private int uploadSlots = DEFAULT_UPLOAD_SLOTS;
  private int maxCorruptPieces = 3;
  private long maxUploadBytesPerSec = DEFAULT_MAX_UPLOAD_BPS;
  private long maxDownloadBytesPerSec = DEFAULT_MAX_DOWNLOAD_BPS;

  // Path settings
  private String downloadDirectory = DEFAULT_DOWNLOAD_DIR;
  private String stateDirectory = DEFAULT_STATE_DIR;
  private String nextStateDirectory;

  // Feature toggles
  private boolean dhtEnabled = DEFAULT_DHT_ENABLED;
  private boolean seedAfterComplete = true;
  private boolean pexEnabled = DEFAULT_PEX_ENABLED;
  private boolean lsdEnabled = DEFAULT_LSD_ENABLED;
  private String transport = "auto";
  private int dhtPort = DEFAULT_DHT_PORT;
  private List<String> dhtBootstrapNodes = getDefaultBootstrapNodes();

  // Logging settings
  private String logLevel = "INFO";
  private String logFile = null;
  private int logMaxFileKB = 10240;
  private int logBackupCount = 5;
  private String blocklistPath = "";

  // Advanced settings
  private int pieceTimeout = DEFAULT_PIECE_TIMEOUT_MS;
  private int requestQueueSize = DEFAULT_REQUEST_QUEUE_SIZE;
  private int peerTimeoutSeconds = 180;
  private int maxActiveDownloads = 3;
  private int maxActiveSeeds = 5;
  private int maxActiveTorrents = 0;
  private int connectionTimeoutMs = DEFAULT_CONNECTION_TIMEOUT_MS;
  private boolean upnpEnabled = false;
  private boolean autoStart = true;
  /** Whether the desktop app looks for a newer version of itself (off until the person turns it on). */
  private boolean checkForUpdates = false;
  private com.example.jtorrent.encryption.EncryptionMode encryption = com.example.jtorrent.encryption.EncryptionMode.DISABLED;
  private List<String> trackerBlacklist = new ArrayList<>();
  private List<String> relays = new ArrayList<>(ReleaseConfig.relays());
  private List<String> sharedRoots = new ArrayList<>();

  // Metadata fetching settings (for magnet links)
  private int metadataConnectTimeoutMs = DEFAULT_METADATA_CONNECT_TIMEOUT_MS;
  private int metadataConnectRetries = DEFAULT_METADATA_CONNECT_RETRIES;
  private int metadataParallelPeers = DEFAULT_METADATA_PARALLEL_PEERS;
  private int metadataPieceTimeoutMs = DEFAULT_METADATA_PIECE_TIMEOUT_MS;

  // Web server settings
  private int webPort = 8080;
  private int webSocketPort = 8081;
  private int streamPort = 8082;
  /** Given for this run only (the command line, or an old file); never written. Null: none was given. */
  private String webPassword;
  /** What the web password is checked against: a salted hash, never the password itself. */
  private String webPasswordHash = "";
  private boolean webPasswordFromFile;

  public static Config fromFile(Path configPath) throws IOException {
    String content = Files.readString(configPath);
    return fromJson(content);
  }

  public static Config fromJson(String json) {
    Object parsed;
    try {
      parsed = Json.parse(json);
    } catch (JsonException e) {
      throw new IllegalArgumentException("Invalid configuration: " + e.getMessage(), e);
    }
    if (!(parsed instanceof Map<?, ?> raw)) {
      throw new IllegalArgumentException("Invalid configuration: the top level must be a JSON object");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> map = (Map<String, Object>) raw;
    Config config = new Config();

    config.port = intValue(map, "port", config.port);
    config.maxGlobalPeers = intValue(map, "maxGlobalPeers", config.maxGlobalPeers);
    config.maxPeers = intValue(map, "maxPeers", config.maxPeers);
    config.listenAddress = textValue(map, "listenAddress", config.listenAddress);
    config.uploadSlots = intValue(map, "uploadSlots", config.uploadSlots);
    config.maxCorruptPieces = intValue(map, "maxCorruptPieces", config.maxCorruptPieces);
    config.maxUploadBytesPerSec = longValue(map, "maxUploadKBps", config.maxUploadBytesPerSec / 1024) * 1024;
    config.maxDownloadBytesPerSec = longValue(map, "maxDownloadKBps", config.maxDownloadBytesPerSec / 1024) * 1024;
    config.downloadDirectory = textValue(map, "downloadDirectory", config.downloadDirectory);
    config.stateDirectory = textValue(map, "stateDirectory", config.stateDirectory);
    config.seedAfterComplete = booleanValue(map, "seedAfterComplete", config.seedAfterComplete);
    config.dhtEnabled = booleanValue(map, "dhtEnabled", config.dhtEnabled);
    config.pexEnabled = booleanValue(map, "pexEnabled", config.pexEnabled);
    config.lsdEnabled = booleanValue(map, "lsdEnabled", config.lsdEnabled);
    if (map.containsKey("transport")) {
      String transport = textValue(map, "transport", config.transport);
      if (!TRANSPORTS.contains(transport)) {
        throw new IllegalArgumentException("Invalid configuration: \"transport\" must be auto, tcp or utp but is \""
            + transport + "\"");
      }
      config.transport = transport;
    }
    config.logLevel = textValue(map, "logLevel", config.logLevel);
    config.blocklistPath = textValue(map, "blocklistPath", config.blocklistPath);
    config.logFile = textValue(map, "logFile", config.logFile);
    if (map.containsKey("encryption")) {
      String mode = textValue(map, "encryption", config.encryption.id());
      try {
        config.encryption = com.example.jtorrent.encryption.EncryptionMode.parse(mode);
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException("Invalid configuration: \"encryption\" must be disabled, enabled or forced but is \""
            + mode + "\"");
      }
    } else if (booleanValue(map, "encryptionEnabled", false)) {
      config.encryption = com.example.jtorrent.encryption.EncryptionMode.ENABLED; // key of older versions
    }
    config.metadataConnectTimeoutMs = intValue(map, "metadataConnectTimeoutMs", config.metadataConnectTimeoutMs);
    config.metadataConnectRetries = intValue(map, "metadataConnectRetries", config.metadataConnectRetries);
    config.metadataParallelPeers = intValue(map, "metadataParallelPeers", config.metadataParallelPeers);
    config.metadataPieceTimeoutMs = intValue(map, "metadataPieceTimeoutMs", config.metadataPieceTimeoutMs);
    config.connectionTimeoutMs = intValue(map, "connectionTimeoutMs", config.connectionTimeoutMs);
    config.upnpEnabled = booleanValue(map, "upnpEnabled", config.upnpEnabled);
    config.autoStart = booleanValue(map, "autoStart", config.autoStart);
    config.checkForUpdates = booleanValue(map, "checkForUpdates", config.checkForUpdates);
    config.dhtPort = intValue(map, "dhtPort", config.dhtPort);
    config.dhtBootstrapNodes = textListValue(map, "dhtBootstrapNodes", config.dhtBootstrapNodes);
    config.pieceTimeout = intValue(map, "pieceTimeoutMs", config.pieceTimeout);
    config.requestQueueSize = intValue(map, "requestQueueSize", config.requestQueueSize);
    config.peerTimeoutSeconds = intValue(map, "peerTimeoutSeconds", config.peerTimeoutSeconds);
    config.logMaxFileKB = Math.max(1, intValue(map, "logMaxFileKB", config.logMaxFileKB));
    config.logBackupCount = Math.max(1, intValue(map, "logBackupCount", config.logBackupCount));
    config.maxActiveDownloads = intValue(map, "maxActiveDownloads", config.maxActiveDownloads);
    config.maxActiveSeeds = intValue(map, "maxActiveSeeds", config.maxActiveSeeds);
    config.maxActiveTorrents = intValue(map, "maxActiveTorrents", config.maxActiveTorrents);
    config.webPort = intValue(map, "webPort", config.webPort);
    config.webPasswordHash = textValue(map, "webPasswordHash", config.webPasswordHash);
    config.webPassword = textValue(map, "webPassword", null);
    config.webPasswordFromFile = config.webPassword != null;
    config.webSocketPort = intValue(map, "webSocketPort", config.webSocketPort);
    config.streamPort = intValue(map, "streamPort", config.streamPort);
    config.sharedRoots = textListValue(map, "sharedRoots", config.sharedRoots);
    config.relays = textListValue(map, "relays", config.relays);
    for (int i = 0; i < config.relays.size(); i++) {
      try {
        com.example.jtorrent.relay.RelayEndpoint.parse(config.relays.get(i));
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException("Invalid configuration: \"relays\"[" + i + "] - " + e.getMessage(), e);
      }
    }
    return config;
  }

  private static IllegalArgumentException wrongType(String key, String expected, Object found) {
    return new IllegalArgumentException(
        "Invalid configuration: \"" + key + "\" must be " + expected + " but is " + Json.write(found));
  }

  private static long longValue(Map<String, Object> map, String key, long fallback) {
    if (!map.containsKey(key)) {
      return fallback;
    }
    Object value = map.get(key);
    if (!(value instanceof Long number)) {
      throw wrongType(key, "a whole number", value);
    }
    return number;
  }

  private static int intValue(Map<String, Object> map, String key, int fallback) {
    long value = longValue(map, key, fallback);
    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
      throw new IllegalArgumentException("Invalid configuration: \"" + key + "\" is out of range: " + value);
    }
    return (int) value;
  }

  private static boolean booleanValue(Map<String, Object> map, String key, boolean fallback) {
    if (!map.containsKey(key)) {
      return fallback;
    }
    Object value = map.get(key);
    if (!(value instanceof Boolean flag)) {
      throw wrongType(key, "true or false", value);
    }
    return flag;
  }

  private static List<String> textListValue(Map<String, Object> map, String key, List<String> fallback) {
    if (!map.containsKey(key)) {
      return fallback;
    }
    Object value = map.get(key);
    if (value instanceof List<?> items && items.stream().allMatch(String.class::isInstance)) {
      List<String> texts = new ArrayList<>();
      items.forEach(item -> texts.add((String) item));
      return texts;
    }
    throw wrongType(key, "a list of text", value);
  }

  private static String textValue(Map<String, Object> map, String key, String fallback) {
    if (!map.containsKey(key)) {
      return fallback;
    }
    Object value = map.get(key);
    if (!(value instanceof String text)) {
      throw wrongType(key, "text", value);
    }
    return text;
  }

  /**
   * Export configuration to JSON.
   *
   * @return JSON string
   */
  public String toJson() {
    Map<String, Object> map = new java.util.LinkedHashMap<>();
    map.put("port", port);
    map.put("maxPeers", maxPeers);
    map.put("maxGlobalPeers", maxGlobalPeers);
    map.put("listenAddress", listenAddress);
    map.put("uploadSlots", uploadSlots);
    map.put("maxCorruptPieces", maxCorruptPieces);
    map.put("maxUploadKBps", maxUploadBytesPerSec / 1024);
    map.put("maxDownloadKBps", maxDownloadBytesPerSec / 1024);
    map.put("downloadDirectory", downloadDirectory);
    map.put("stateDirectory", getConfiguredStateDirectory());
    map.put("seedAfterComplete", seedAfterComplete);
    map.put("dhtEnabled", dhtEnabled);
    map.put("pexEnabled", pexEnabled);
    map.put("lsdEnabled", lsdEnabled);
    map.put("transport", transport);
    map.put("logLevel", logLevel);
    if (logFile != null) {
      map.put("logFile", logFile);
    }
    if (!blocklistPath.isEmpty()) {
      map.put("blocklistPath", blocklistPath);
    }
    map.put("encryption", encryption.id());
    map.put("metadataConnectTimeoutMs", metadataConnectTimeoutMs);
    map.put("metadataConnectRetries", metadataConnectRetries);
    map.put("metadataParallelPeers", metadataParallelPeers);
    map.put("metadataPieceTimeoutMs", metadataPieceTimeoutMs);
    map.put("connectionTimeoutMs", connectionTimeoutMs);
    map.put("upnpEnabled", upnpEnabled);
    map.put("autoStart", autoStart);
    map.put("checkForUpdates", checkForUpdates);
    map.put("dhtPort", dhtPort);
    map.put("dhtBootstrapNodes", dhtBootstrapNodes);
    map.put("pieceTimeoutMs", pieceTimeout);
    map.put("requestQueueSize", requestQueueSize);
    map.put("peerTimeoutSeconds", peerTimeoutSeconds);
    map.put("logMaxFileKB", logMaxFileKB);
    map.put("logBackupCount", logBackupCount);
    map.put("maxActiveDownloads", maxActiveDownloads);
    map.put("maxActiveSeeds", maxActiveSeeds);
    map.put("maxActiveTorrents", maxActiveTorrents);
    map.put("webPort", webPort);
    map.put("webPasswordHash", webPasswordHash);
    map.put("webSocketPort", webSocketPort);
    map.put("streamPort", streamPort);
    map.put("sharedRoots", new ArrayList<>(sharedRoots));
    map.put("relays", new ArrayList<>(relays));
    return Json.writePretty(map);
  }

  /**
   * Save configuration to file.
   *
   * @param configPath path to save to
   * @throws IOException if file cannot be written
   */
  public void save(Path configPath) throws IOException {
    Files.writeString(configPath, toJson());
  }

  /**
   * Get default DHT bootstrap nodes.
   *
   * @return list of bootstrap nodes
   */
  public static List<String> getDefaultBootstrapNodes() {
    List<String> nodes = new ArrayList<>();
    nodes.add("router.bittorrent.com:6881");
    nodes.add("dht.transmissionbt.com:6881");
    nodes.add("router.utorrent.com:6881");
    return nodes;
  }

  // Getters and setters

  public int getPort() {
    return port;
  }

  public void setPort(int port) {
    this.port = port;
  }

  public int getMaxPeers() {
    return maxPeers;
  }

  public void setMaxPeers(int maxPeers) {
    this.maxPeers = maxPeers;
  }

  /**
   * Most peer connections across all torrents together.
   *
   * @return limit
   */
  public int getMaxGlobalPeers() {
    return maxGlobalPeers;
  }

  public void setMaxGlobalPeers(int maxGlobalPeers) {
    this.maxGlobalPeers = maxGlobalPeers;
  }

  public String getListenAddress() {
    return listenAddress;
  }

  public void setListenAddress(String listenAddress) {
    this.listenAddress = listenAddress;
  }

  public int getUploadSlots() {
    return uploadSlots;
  }

  /** Corrupt pieces from one IP address after which the peer is banned. */
  public int getMaxCorruptPieces() {
    return maxCorruptPieces;
  }

  public void setMaxCorruptPieces(int maxCorruptPieces) {
    this.maxCorruptPieces = maxCorruptPieces;
  }

  public void setUploadSlots(int uploadSlots) {
    this.uploadSlots = uploadSlots;
  }

  public long getMaxUploadBytesPerSec() {
    return maxUploadBytesPerSec;
  }

  public void setMaxUploadBytesPerSec(long maxUploadBytesPerSec) {
    this.maxUploadBytesPerSec = maxUploadBytesPerSec;
  }

  public long getMaxDownloadBytesPerSec() {
    return maxDownloadBytesPerSec;
  }

  public void setMaxDownloadBytesPerSec(long maxDownloadBytesPerSec) {
    this.maxDownloadBytesPerSec = maxDownloadBytesPerSec;
  }

  public String getDownloadDirectory() {
    return downloadDirectory;
  }

  public void setDownloadDirectory(String downloadDirectory) {
    this.downloadDirectory = downloadDirectory;
  }

  public String getStateDirectory() {
    return stateDirectory;
  }

  public void setStateDirectory(String stateDirectory) {
    this.stateDirectory = stateDirectory;
    nextStateDirectory = null;
  }

  /** Profile saved in the settings file. Running services keep using getStateDirectory(). */
  public String getConfiguredStateDirectory() {
    return nextStateDirectory == null ? stateDirectory : nextStateDirectory;
  }

  /** Leave the current identity, queue, shares and checkpoints together until restart. */
  public void setStateDirectoryForNextStart(String directory) {
    nextStateDirectory = stateDirectory.equals(directory) ? null : directory;
  }

  /**
   * Whether a session keeps uploading after its download completes.
   *
   * @return true to keep seeding (default), false to stop on completion
   */
  public boolean isSeedAfterComplete() {
    return seedAfterComplete;
  }

  public void setSeedAfterComplete(boolean seedAfterComplete) {
    this.seedAfterComplete = seedAfterComplete;
  }

  public boolean isDhtEnabled() {
    return dhtEnabled;
  }

  public void setDhtEnabled(boolean dhtEnabled) {
    this.dhtEnabled = dhtEnabled;
  }

  public boolean isPexEnabled() {
    return pexEnabled;
  }

  public void setPexEnabled(boolean pexEnabled) {
    this.pexEnabled = pexEnabled;
  }

  /**
   * Whether torrents are announced to, and peers found on, the local network (BEP 14 Local Service Discovery).
   *
   * @return true by default
   */
  public boolean isLsdEnabled() {
    return lsdEnabled;
  }

  public void setLsdEnabled(boolean lsdEnabled) {
    this.lsdEnabled = lsdEnabled;
  }

  /** The values {@link #getTransport} may have. */
  public static final java.util.List<String> TRANSPORTS = java.util.List.of("auto", "tcp", "utp");

  /**
   * How peers are dialled: {@code tcp}, {@code utp} (BEP 29, on the UDP port shared with the DHT), or {@code auto}
   * (TCP, then uTP when TCP cannot connect). Incoming uTP is accepted unless this is {@code tcp}.
   *
   * @return auto, tcp or utp
   */
  public String getTransport() {
    return transport;
  }

  /**
   * Choose how peers are dialled.
   *
   * @param transport auto, tcp or utp
   */
  public void setTransport(String transport) {
    if (!TRANSPORTS.contains(transport)) {
      throw new IllegalArgumentException("transport must be auto, tcp or utp");
    }
    this.transport = transport;
  }

  public int getDhtPort() {
    return dhtPort;
  }

  public void setDhtPort(int dhtPort) {
    this.dhtPort = dhtPort;
  }

  public List<String> getDhtBootstrapNodes() {
    return new ArrayList<>(dhtBootstrapNodes);
  }

  public void setDhtBootstrapNodes(List<String> dhtBootstrapNodes) {
    this.dhtBootstrapNodes = new ArrayList<>(dhtBootstrapNodes);
  }

  public String getLogLevel() {
    return logLevel;
  }

  public void setLogLevel(String logLevel) {
    this.logLevel = logLevel;
  }

  public String getLogFile() {
    return logFile;
  }

  /**
   * Size at which the log file is rotated.
   *
   * @return kilobytes
   */
  public int getLogMaxFileKB() {
    return logMaxFileKB;
  }

  public void setLogMaxFileKB(int kb) {
    this.logMaxFileKB = Math.max(1, kb);
  }

  /**
   * How many rotated log files are kept next to the current one.
   *
   * @return number of files
   */
  public int getLogBackupCount() {
    return logBackupCount;
  }

  public void setLogBackupCount(int count) {
    this.logBackupCount = Math.max(1, count);
  }

  /**
   * Path of the imported blocklist (P2P plaintext or eMule .dat), reloaded at start; empty if none.
   *
   * @return path or empty string
   */
  public String getBlocklistPath() {
    return blocklistPath;
  }

  public void setBlocklistPath(String blocklistPath) {
    this.blocklistPath = blocklistPath == null ? "" : blocklistPath;
  }

  public void setLogFile(String logFile) {
    this.logFile = logFile;
  }

  public int getPieceTimeout() {
    return pieceTimeout;
  }

  public void setPieceTimeout(int pieceTimeout) {
    this.pieceTimeout = pieceTimeout;
  }

  /**
   * A peer that has sent nothing for this long is disconnected (its blocks are asked of other peers).
   *
   * @return seconds
   */
  public int getPeerTimeoutSeconds() {
    return peerTimeoutSeconds;
  }

  public void setPeerTimeoutSeconds(int seconds) {
    this.peerTimeoutSeconds = Math.max(10, seconds);
  }

  /**
   * Most unfinished torrents running at once (0 = no limit); the others are queued.
   *
   * @return limit
   */
  public int getMaxActiveDownloads() {
    return maxActiveDownloads;
  }

  public void setMaxActiveDownloads(int value) {
    this.maxActiveDownloads = Math.max(0, value);
  }

  /**
   * Most finished (seeding) torrents running at once (0 = no limit).
   *
   * @return limit
   */
  public int getMaxActiveSeeds() {
    return maxActiveSeeds;
  }

  public void setMaxActiveSeeds(int value) {
    this.maxActiveSeeds = Math.max(0, value);
  }

  /**
   * Most torrents of either kind running at once (0 = no limit).
   *
   * @return limit
   */
  public int getMaxActiveTorrents() {
    return maxActiveTorrents;
  }

  public void setMaxActiveTorrents(int value) {
    this.maxActiveTorrents = Math.max(0, value);
  }

  public int getRequestQueueSize() {
    return requestQueueSize;
  }

  public void setRequestQueueSize(int requestQueueSize) {
    this.requestQueueSize = requestQueueSize;
  }

  /**
   * How long an outgoing peer connection may take to be established.
   *
   * @return milliseconds
   */
  public int getConnectionTimeoutMs() {
    return connectionTimeoutMs;
  }

  public void setConnectionTimeoutMs(int connectionTimeoutMs) {
    this.connectionTimeoutMs = connectionTimeoutMs;
  }

  /**
   * Whether to ask the router for a port mapping (stored; the mapping itself is wired separately).
   *
   * @return true if enabled
   */
  public boolean isUpnpEnabled() {
    return upnpEnabled;
  }

  public void setUpnpEnabled(boolean upnpEnabled) {
    this.upnpEnabled = upnpEnabled;
  }

  /**
   * Whether a newly added download starts at once (otherwise it waits until the user resumes it).
   *
   * @return true if downloads start automatically
   */

  public boolean isCheckForUpdates() {
    return checkForUpdates;
  }

  public void setCheckForUpdates(boolean checkForUpdates) {
    this.checkForUpdates = checkForUpdates;
  }

  public boolean isAutoStart() {
    return autoStart;
  }

  public void setAutoStart(boolean autoStart) {
    this.autoStart = autoStart;
  }

  public com.example.jtorrent.encryption.EncryptionMode getEncryption() {
    return encryption;
  }

  public void setEncryption(com.example.jtorrent.encryption.EncryptionMode encryption) {
    this.encryption = encryption;
  }

  public boolean isEncryptionEnabled() {
    return encryption != com.example.jtorrent.encryption.EncryptionMode.DISABLED;
  }

  public void setTrackerBlacklist(List<String> trackerBlacklist) {
    this.trackerBlacklist = new ArrayList<>(trackerBlacklist);
  }

  public int getMetadataConnectTimeoutMs() {
    return metadataConnectTimeoutMs;
  }

  public void setMetadataConnectTimeoutMs(int metadataConnectTimeoutMs) {
    this.metadataConnectTimeoutMs = metadataConnectTimeoutMs;
  }

  public int getMetadataConnectRetries() {
    return metadataConnectRetries;
  }

  public void setMetadataConnectRetries(int metadataConnectRetries) {
    this.metadataConnectRetries = metadataConnectRetries;
  }

  public int getMetadataParallelPeers() {
    return metadataParallelPeers;
  }

  public void setMetadataParallelPeers(int metadataParallelPeers) {
    this.metadataParallelPeers = metadataParallelPeers;
  }

  public int getMetadataPieceTimeoutMs() {
    return metadataPieceTimeoutMs;
  }

  public void setMetadataPieceTimeoutMs(int metadataPieceTimeoutMs) {
    this.metadataPieceTimeoutMs = metadataPieceTimeoutMs;
  }

  public int getWebPort() {
    return webPort;
  }

  public void setWebPort(int webPort) {
    this.webPort = webPort;
  }

  /**
   * Port of the local HTTP stream server media players connect to (0 picks a free port).
   *
   * @return port
   */
  /**
   * The folders the REST API may share from (headless mode), as absolute paths.
   *
   * @return the folders; empty means nothing may be shared through the API
   */
  public List<String> getSharedRoots() {
    return new ArrayList<>(sharedRoots);
  }

  /**
   * The folders the REST API may share from (headless mode). Empty means nothing may be shared through the API; the
   * desktop application and the command line are not limited by it.
   *
   * @param sharedRoots absolute folder paths
   */
  public void setSharedRoots(List<String> sharedRoots) {
    this.sharedRoots = new ArrayList<>(sharedRoots);
  }

  /**
   * The relays this node may use to be reached from the internet: tcp://, ws://, wss:// or https:// addresses. Nothing
   * is built in; the list comes from this file or from the release configuration.
   *
   * @return the relay addresses, in the order they were written
   */
  public List<String> getRelays() {
    return new ArrayList<>(relays);
  }

  public void setRelays(List<String> relays) {
    this.relays = new ArrayList<>(relays);
  }

  public int getStreamPort() {
    return streamPort;
  }

  public void setStreamPort(int streamPort) {
    this.streamPort = streamPort;
  }

  public int getWebSocketPort() {
    return webSocketPort;
  }

  public void setWebSocketPort(int webSocketPort) {
    this.webSocketPort = webSocketPort;
  }

  public String getWebPassword() {
    return webPassword;
  }

  public String getWebPasswordHash() {
    return webPasswordHash;
  }

  public void setWebPasswordHash(String webPasswordHash) {
    this.webPasswordHash = webPasswordHash == null ? "" : webPasswordHash;
  }

  /** Whether the plain password in this object was read from a settings file (and so is to be replaced by a hash). */
  public boolean isWebPasswordFromFile() {
    return webPasswordFromFile;
  }

  public void setWebPassword(String webPassword) {
    this.webPasswordFromFile = false;
    this.webPassword = webPassword;
  }

  /**
   * Create a copy of this configuration.
   *
   * @return a new Config object with the same values
   */
  public Config copy() {
    Config copy = new Config();
    copy.port = this.port;
    copy.maxPeers = this.maxPeers;
    copy.maxGlobalPeers = this.maxGlobalPeers;
    copy.listenAddress = this.listenAddress;
    copy.uploadSlots = this.uploadSlots;
    copy.maxCorruptPieces = this.maxCorruptPieces;
    copy.maxUploadBytesPerSec = this.maxUploadBytesPerSec;
    copy.maxDownloadBytesPerSec = this.maxDownloadBytesPerSec;
    copy.downloadDirectory = this.downloadDirectory;
    copy.stateDirectory = this.stateDirectory;
    copy.nextStateDirectory = this.nextStateDirectory;
    copy.dhtEnabled = this.dhtEnabled;
    copy.seedAfterComplete = this.seedAfterComplete;
    copy.pexEnabled = this.pexEnabled;
    copy.lsdEnabled = this.lsdEnabled;
    copy.transport = this.transport;
    copy.dhtPort = this.dhtPort;
    copy.dhtBootstrapNodes = new ArrayList<>(this.dhtBootstrapNodes);
    copy.logLevel = this.logLevel;
    copy.logFile = this.logFile;
    copy.blocklistPath = this.blocklistPath;
    copy.pieceTimeout = this.pieceTimeout;
    copy.requestQueueSize = this.requestQueueSize;
    copy.peerTimeoutSeconds = this.peerTimeoutSeconds;
    copy.logMaxFileKB = this.logMaxFileKB;
    copy.logBackupCount = this.logBackupCount;
    copy.maxActiveDownloads = this.maxActiveDownloads;
    copy.maxActiveSeeds = this.maxActiveSeeds;
    copy.maxActiveTorrents = this.maxActiveTorrents;
    copy.encryption = this.encryption;
    copy.trackerBlacklist = new ArrayList<>(this.trackerBlacklist);
    copy.metadataConnectTimeoutMs = this.metadataConnectTimeoutMs;
    copy.metadataConnectRetries = this.metadataConnectRetries;
    copy.metadataParallelPeers = this.metadataParallelPeers;
    copy.metadataPieceTimeoutMs = this.metadataPieceTimeoutMs;
    copy.connectionTimeoutMs = this.connectionTimeoutMs;
    copy.upnpEnabled = this.upnpEnabled;
    copy.autoStart = this.autoStart;
    copy.checkForUpdates = this.checkForUpdates;
    copy.webPort = this.webPort;
    copy.webSocketPort = this.webSocketPort;
    copy.streamPort = this.streamPort;
    copy.relays = new ArrayList<>(this.relays);
    copy.sharedRoots = new ArrayList<>(this.sharedRoots);
    copy.webPassword = this.webPassword;
    copy.webPasswordHash = this.webPasswordHash;
    return copy;
  }

  /**
   * Copy values from another Config object.
   *
   * @param other the Config to copy from
   */
  public void copyFrom(Config other) {
    this.port = other.port;
    this.maxPeers = other.maxPeers;
    this.maxGlobalPeers = other.maxGlobalPeers;
    this.listenAddress = other.listenAddress;
    this.uploadSlots = other.uploadSlots;
    this.maxCorruptPieces = other.maxCorruptPieces;
    this.maxUploadBytesPerSec = other.maxUploadBytesPerSec;
    this.maxDownloadBytesPerSec = other.maxDownloadBytesPerSec;
    this.downloadDirectory = other.downloadDirectory;
    this.stateDirectory = other.stateDirectory;
    this.nextStateDirectory = other.nextStateDirectory;
    this.dhtEnabled = other.dhtEnabled;
    this.seedAfterComplete = other.seedAfterComplete;
    this.pexEnabled = other.pexEnabled;
    this.lsdEnabled = other.lsdEnabled;
    this.transport = other.transport;
    this.dhtPort = other.dhtPort;
    this.dhtBootstrapNodes = new ArrayList<>(other.dhtBootstrapNodes);
    this.logLevel = other.logLevel;
    this.logFile = other.logFile;
    this.blocklistPath = other.blocklistPath;
    this.pieceTimeout = other.pieceTimeout;
    this.requestQueueSize = other.requestQueueSize;
    this.peerTimeoutSeconds = other.peerTimeoutSeconds;
    this.logMaxFileKB = other.logMaxFileKB;
    this.logBackupCount = other.logBackupCount;
    this.maxActiveDownloads = other.maxActiveDownloads;
    this.maxActiveSeeds = other.maxActiveSeeds;
    this.maxActiveTorrents = other.maxActiveTorrents;
    this.encryption = other.encryption;
    this.trackerBlacklist = new ArrayList<>(other.trackerBlacklist);
    this.metadataConnectTimeoutMs = other.metadataConnectTimeoutMs;
    this.metadataConnectRetries = other.metadataConnectRetries;
    this.metadataParallelPeers = other.metadataParallelPeers;
    this.metadataPieceTimeoutMs = other.metadataPieceTimeoutMs;
    this.connectionTimeoutMs = other.connectionTimeoutMs;
    this.upnpEnabled = other.upnpEnabled;
    this.autoStart = other.autoStart;
    this.checkForUpdates = other.checkForUpdates;
    this.webPort = other.webPort;
    this.webSocketPort = other.webSocketPort;
    this.streamPort = other.streamPort;
    this.relays = new ArrayList<>(other.relays);
    this.sharedRoots = new ArrayList<>(other.sharedRoots);
    this.webPassword = other.webPassword;
    this.webPasswordHash = other.webPasswordHash;
  }

  @Override
  public String toString() {
    return String.format("Config[port=%d, maxPeers=%d, uploadSlots=%d, "
        + "maxUpload=%d KB/s, maxDownload=%d KB/s, dht=%b, pex=%b]",
        port, maxPeers, uploadSlots,
        maxUploadBytesPerSec / 1024, maxDownloadBytesPerSec / 1024,
        dhtEnabled, pexEnabled);
  }
}
