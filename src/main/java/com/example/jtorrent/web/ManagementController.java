package com.example.jtorrent.web;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TrackerStatus;
import com.example.jtorrent.app.BlocklistPresenter;
import com.example.jtorrent.app.FileProgressPresenter;
import com.example.jtorrent.app.SettingsPresenter;
import com.example.jtorrent.app.TorrentCreationPresenter;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.storage.FilePriority;
import java.io.File;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything the desktop window can do that the basic torrent routes do not: details of a torrent, file priorities,
 * peer actions, all settings, blocklist import, torrent creation, pause and resume of every torrent. Each action uses
 * the same presenter or service as the window, so the two cannot disagree.
 */
public class ManagementController {

  private final AppServices services;
  private final com.example.jtorrent.platform.FileManager fileManager;

  /**
   * Create the controller.
   *
   * @param services the shared services
   */
  public ManagementController(AppServices services) {
    this(services, new com.example.jtorrent.platform.FileManager());
  }

  ManagementController(AppServices services, com.example.jtorrent.platform.FileManager fileManager) {
    this.services = services;
    this.fileManager = fileManager;
  }

  /**
   * How this computer is connected: NAT, addresses, port mapping, carrier-grade NAT, relay and what to expect.
   *
   * @param refresh true to check again instead of using the result of the last minute
   * @return JSON envelope
   */
  public String network(boolean refresh) {
    try {
      return JsonResponse.success(services.networkReport(refresh).toJson());
    } catch (RuntimeException e) {
      return JsonResponse.error("The network check failed: " + e.getMessage());
    }
  }

  /**
   * Show a torrent's folder, or one of its files, in this computer's file manager. The caller names a file by index
   * only; the path comes from the session.
   *
   * @param hash info hash in hex
   * @param body {@code {"index": n}} for one file, or empty for the folder
   * @param client who asked: only this computer may, as the window opens here
   * @return JSON envelope with the path that was shown
   */
  public String reveal(String hash, String body, InetAddress client) {
    if (client == null || !client.isLoopbackAddress()) {
      return JsonResponse.error("Folders can only be opened from the computer that runs PeerNexus");
    }
    TorrentSession session = services.sessions().getSession(hash);
    if (session == null) {
      return JsonResponse.error("Torrent not found");
    }
    try {
      int index = -1;
      if (body != null && !body.isBlank()) {
        Object value = JsonResponse.parse(body).get("index");
        if (value != null) {
          if (!(value instanceof Number number) || number.doubleValue() != number.intValue()
              || number.intValue() < 0) {
            return JsonResponse.error("\"index\" must be a file number");
          }
          index = number.intValue();
        }
      }
      java.nio.file.Path path = session.savedPath(index);
      fileManager.show(path);
      return JsonResponse.success(Map.of("path", path.toAbsolutePath().toString()));
    } catch (java.io.IOException | IllegalArgumentException failure) {
      return JsonResponse.error(failure.getMessage());
    }
  }

  /**
   * Details of one torrent: files with progress and priority, trackers and the piece map.
   *
   * @param hash info hash in hex
   * @return JSON envelope
   */
  public String details(String hash) {
    TorrentSession session = services.sessions().getSession(hash);
    if (session == null) {
      return JsonResponse.error("Torrent not found");
    }
    TorrentFile torrent = services.sessions().torrentFileOf(hash);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("hash", hash);
    out.put("contentDirectory", session.getContentDirectory().toAbsolutePath().toString());
    if (session.isAwaitingFileSelection()) {
      try {
        out.put("usableBytes", session.usableDownloadBytes());
      } catch (java.io.IOException failure) {
        out.put("spaceError", failure.getMessage());
      }
    }
    out.put("name", torrent != null ? torrent.name() : session.getName());
    out.put("running", session.isRunning());
    out.put("awaitingFiles", session.isAwaitingFileSelection());
    out.put("complete", session.isComplete());
    out.put("files", files(session, torrent));
    out.put("trackers", trackers(session, torrent));
    out.put("connectingPeers", session.getConnectingPeerCount());
    out.put("waitingPeers", session.getWaitingPeerCount());
    out.put("pieces", pieces(session, torrent));
    return JsonResponse.success(out);
  }

  private List<Map<String, Object>> files(TorrentSession session, TorrentFile torrent) {
    List<Map<String, Object>> files = new ArrayList<>();
    if (torrent == null) {
      return files;
    }
    List<String> paths = new ArrayList<>();
    List<Long> sizes = new ArrayList<>();
    List<FileEntry> entries = torrent.files();
    if (entries == null || entries.isEmpty()) {
      paths.add(torrent.name());
      sizes.add(torrent.totalLength());
    } else {
      for (FileEntry entry : entries) {
        paths.add(String.join("/", entry.path()));
        sizes.add(entry.length());
      }
    }
    List<FileProgressPresenter.FileProgress> progress = FileProgressPresenter.compute(paths, sizes,
        torrent.pieceLength(), session.getCompletedPiecesSnapshot());
    for (int i = 0; i < progress.size(); i++) {
      Map<String, Object> file = new LinkedHashMap<>();
      file.put("index", i);
      file.put("path", progress.get(i).path());
      file.put("size", progress.get(i).size());
      file.put("progress", progress.get(i).progress());
      file.put("priority", session.getFilePriority(i).name());
      if (entries != null && i < entries.size() && entries.get(i).isPadding()) {
        file.put("padding", true);
      }
      String path = progress.get(i).path();
      if (com.example.jtorrent.player.PlayableFiles.isPlayable(path)) {
        file.put("media", com.example.jtorrent.player.PlayableFiles.isAudio(path) ? "audio" : "video");
      }
      files.add(file);
    }
    return files;
  }

  private List<Map<String, Object>> trackers(TorrentSession session, TorrentFile torrent) {
    List<Map<String, Object>> trackers = new ArrayList<>();
    List<TrackerStatus> statuses = session.getTrackerStatuses();
    if (statuses.isEmpty() && torrent != null) {
      statuses = torrent.announceList().stream().map(uri -> TrackerStatus.notContacted(uri.toString())).toList();
    }
    for (TrackerStatus status : statuses) {
      Map<String, Object> tracker = new LinkedHashMap<>();
      tracker.put("url", status.url());
      tracker.put("state", status.state().name());
      tracker.put("seeders", status.seeders());
      tracker.put("leechers", status.leechers());
      tracker.put("peers", status.peers());
      tracker.put("announces", status.announces());
      tracker.put("message", status.message());
      trackers.add(tracker);
    }
    return trackers;
  }

  private Map<String, Object> pieces(TorrentSession session, TorrentFile torrent) {
    BitSet done = session.getCompletedPiecesSnapshot();
    int total = torrent == null ? 0 : torrent.pieceCount();
    Map<String, Object> pieces = new LinkedHashMap<>();
    pieces.put("total", total);
    pieces.put("completed", done.cardinality());
    StringBuilder bits = new StringBuilder();
    for (int i = 0; i < total; i++) {
      bits.append(done.get(i) ? '1' : '0');
    }
    pieces.put("bitfield", bits.toString());
    return pieces;
  }

  /**
   * The choice of files of a torrent received from a link is made: let its download start.
   *
   * @param hash info hash in hex
   * @return JSON envelope
   */
  public String confirmFiles(String hash) {
    return confirmFiles(hash, "");
  }

  public String confirmFiles(String hash, String body) {
    TorrentSession session = services.sessions().getSession(hash);
    if (session == null) {
      return JsonResponse.error("Torrent not found");
    }
    Map<String, Object> request = JsonResponse.parse(body);
    if (!request.isEmpty()) {
      if (request.size() != 2 || !(request.get("priorities") instanceof String priorities)
          || !(request.get("expected") instanceof String expected)) {
        return JsonResponse.error("Expected priorities and expected as strings in file order");
      }
      try {
        session.commitSelection(expected, priorities);
        return JsonResponse.success(Map.of("hash", hash, "status", "confirmed"));
      } catch (java.util.ConcurrentModificationException changed) {
        throw new HttpStatusException(409, changed.getMessage());
      } catch (java.io.IOException failure) {
        return JsonResponse.error(failure.getMessage());
      }
    }
    if (!session.isAwaitingFileSelection()) {
      return JsonResponse.error("This torrent is not waiting for a choice of files");
    }
    try {
      session.checkSelectionCapacity();
    } catch (java.io.IOException failure) {
      return JsonResponse.error(failure.getMessage());
    }
    session.confirmFileSelection();
    return JsonResponse.success(Map.of("hash", hash, "status", "confirmed"));
  }

  /**
   * Change the priority of one file.
   *
   * @param hash info hash in hex
   * @param index file index
   * @param body {"priority": "SKIP|LOW|NORMAL|HIGH"}
   * @return JSON envelope
   */
  public String setFilePriority(String hash, String index, String body) {
    TorrentSession session = services.sessions().getSession(hash);
    if (session == null) {
      return JsonResponse.error("Torrent not found");
    }
    Map<String, Object> request = JsonResponse.parse(body);
    FilePriority priority;
    try {
      priority = FilePriority.valueOf(String.valueOf(request.get("priority")).trim().toUpperCase());
    } catch (IllegalArgumentException e) {
      return JsonResponse.error("priority must be one of SKIP, LOW, NORMAL, HIGH");
    }
    int fileIndex;
    try {
      fileIndex = Integer.parseInt(index);
    } catch (NumberFormatException invalid) {
      return JsonResponse.error("Invalid file index");
    }
    TorrentFile torrent = services.sessions().torrentFileOf(hash);
    int fileCount = torrent == null ? 0 : Math.max(1, torrent.files().size());
    if (fileIndex < 0 || fileIndex >= fileCount) {
      return JsonResponse.error("The torrent has no file " + fileIndex);
    }
    session.setFilePriority(fileIndex, priority);
    return JsonResponse.success(Map.of("index", fileIndex, "priority", priority.name()));
  }

  /**
   * Ban an address for every torrent and close its connections.
   *
   * @param hash info hash of the torrent whose peer list the request came from
   * @param body {"ip": "203.0.113.9"}
   * @return JSON envelope with the number of connections closed
   */
  public String banPeer(String hash, String body) {
    TorrentSession session = services.sessions().getSession(hash);
    if (session == null) {
      return JsonResponse.error("Torrent not found");
    }
    InetAddress address = literal(JsonResponse.parse(body).get("ip"));
    if (address == null) {
      return JsonResponse.error("A literal IPv4 or IPv6 address is required");
    }
    var result = services.sessions().banAddress(address);
    return JsonResponse.success(Map.of("closed", result.closed(), "saved", result.saved()));
  }

  /**
   * Disconnect one peer of one torrent.
   *
   * @param hash info hash in hex
   * @param body {"address": "203.0.113.10:6881"}
   * @return JSON envelope
   */
  public String disconnectPeer(String hash, String body) {
    TorrentSession session = services.sessions().getSession(hash);
    if (session == null) {
      return JsonResponse.error("Torrent not found");
    }
    Map<String, Object> request = JsonResponse.parse(body);
    InetSocketAddress peer = endpoint(request);
    if (peer == null) {
      return JsonResponse.error("Use a literal IP address and a port from 1 to 65535");
    }
    return JsonResponse.success(Map.of("disconnected", services.peerControl(session).disconnectPeer(peer)));
  }

  private static InetAddress literal(Object raw) {
    if (!(raw instanceof String text)) {
      return null;
    }
    String ip = text.strip();
    if (ip.startsWith("/")) {
      ip = ip.substring(1);
    }
    if (ip.startsWith("[") && ip.endsWith("]") && ip.contains(":")) {
      ip = ip.substring(1, ip.length() - 1);
    }
    return com.example.jtorrent.core.IPBanlistManager.literal(ip);
  }

  private static InetSocketAddress endpoint(Map<String, Object> request) {
    InetAddress ip;
    int port;
    if (request.containsKey("ip") || request.containsKey("port")) {
      if (!(request.get("port") instanceof Number n) || n.doubleValue() != n.intValue()) {
        return null;
      }
      port = n.intValue();
      ip = literal(request.get("ip"));
    } else if (request.get("address") instanceof String address) {
      int colon = address.lastIndexOf(':');
      if (colon < 1 || !address.substring(colon + 1).matches("[0-9]{1,5}")) {
        return null;
      }
      String host = address.substring(0, colon);
      if (host.contains(":") && !host.endsWith("]")) {
        return null;
      }
      ip = literal(host);
      port = Integer.parseInt(address.substring(colon + 1));
    } else {
      return null;
    }
    return ip == null || port < 1 || port > 65535 ? null : new InetSocketAddress(ip, port);
  }

  /**
   * All settings of the settings dialog (never the web password).
   *
   * @return JSON envelope
   */
  public String getSettings() {
    synchronized (services.store()) {
      return JsonResponse.success(toMap(new SettingsPresenter(services).load()));
    }
  }

  /**
   * Change settings: the fields given replace the current ones, then the same validation as the dialog runs and
   * nothing changes unless every field is valid.
   *
   * @param body JSON object with any of the settings
   * @return JSON envelope; on invalid fields {@code errors} names each one
   */
  public String putSettings(String body) {
    synchronized (services.store()) {
      return mergeSettings(body);
    }
  }

  private String mergeSettings(String body) {
    SettingsPresenter presenter = new SettingsPresenter(services);
    SettingsPresenter.Form current = presenter.load();
    Map<String, Object> changes = new LinkedHashMap<>(JsonResponse.parse(body));
    Map<String, Object> merged = toMap(current);
    if (changes.containsKey("expected")) {
      Object baseline = changes.remove("expected");
      if (!(baseline instanceof Map<?, ?> expected) || !expected.keySet().equals(changes.keySet())) {
        return JsonResponse.error("Expected settings must match the edited fields");
      }
      for (String key : changes.keySet()) {
        if (!java.util.Objects.equals(merged.get(key), expected.get(key))
            && !java.util.Objects.equals(merged.get(key), changes.get(key))) {
          return JsonResponse.error("An edited setting changed elsewhere. Revert to load the latest settings before editing again.");
        }
      }
    }
    for (String key : changes.keySet()) {
      if (!merged.containsKey(key)) {
        return JsonResponse.error("Unknown setting: " + key);
      }
    }
    merged.putAll(changes);
    SettingsPresenter.Result result = presenter.apply(form(merged));
    if (!result.ok()) {
      Map<String, Object> failure = new LinkedHashMap<>();
      failure.put("success", false);
      failure.put("error", result.message() == null || result.message().isBlank() ? "Some settings are invalid"
          : result.message());
      failure.put("errors", result.errors());
      return JsonResponse.toJson(failure);
    }
    return JsonResponse.success(Map.of("ok", true, "message", result.message()));
  }

  private static Map<String, Object> toMap(SettingsPresenter.Form form) {
    Map<String, Object> map = new LinkedHashMap<>();
    // The native runtime cannot enumerate record components without reflection metadata.
    map.put("port", form.port());
    map.put("maxPeers", form.maxPeers());
    map.put("connectionTimeoutSeconds", form.connectionTimeoutSeconds());
    map.put("upnpEnabled", form.upnpEnabled());
    map.put("maxUploadKBps", form.maxUploadKBps());
    map.put("maxDownloadKBps", form.maxDownloadKBps());
    map.put("uploadSlots", form.uploadSlots());
    map.put("dhtEnabled", form.dhtEnabled());
    map.put("dhtPort", form.dhtPort());
    map.put("bootstrapNodes", form.bootstrapNodes());
    map.put("downloadDirectory", form.downloadDirectory());
    map.put("stateDirectory", form.stateDirectory());
    map.put("autoStart", form.autoStart());
    map.put("seedAfterComplete", form.seedAfterComplete());
    map.put("logLevel", form.logLevel());
    map.put("logFile", form.logFile());
    map.put("pieceTimeoutSeconds", form.pieceTimeoutSeconds());
    map.put("requestQueueSize", form.requestQueueSize());
    map.put("streamPort", form.streamPort());
    map.put("encryption", form.encryption());
    map.put("maxActiveDownloads", form.maxActiveDownloads());
    map.put("maxActiveSeeds", form.maxActiveSeeds());
    map.put("maxActiveTorrents", form.maxActiveTorrents());
    map.put("checkForUpdates", form.checkForUpdates());
    return map;
  }

  private static SettingsPresenter.Form form(Map<String, Object> values) {
    return new SettingsPresenter.Form(
        String.valueOf(values.get("port")),
        String.valueOf(values.get("maxPeers")),
        String.valueOf(values.get("connectionTimeoutSeconds")),
        Boolean.parseBoolean(String.valueOf(values.get("upnpEnabled"))),
        String.valueOf(values.get("maxUploadKBps")),
        String.valueOf(values.get("maxDownloadKBps")),
        String.valueOf(values.get("uploadSlots")),
        Boolean.parseBoolean(String.valueOf(values.get("dhtEnabled"))),
        String.valueOf(values.get("dhtPort")),
        String.valueOf(values.get("bootstrapNodes")),
        String.valueOf(values.get("downloadDirectory")),
        String.valueOf(values.get("stateDirectory")),
        Boolean.parseBoolean(String.valueOf(values.get("autoStart"))),
        Boolean.parseBoolean(String.valueOf(values.get("seedAfterComplete"))),
        String.valueOf(values.get("logLevel")),
        String.valueOf(values.get("logFile")),
        String.valueOf(values.get("pieceTimeoutSeconds")),
        String.valueOf(values.get("requestQueueSize")),
        String.valueOf(values.get("streamPort")),
        String.valueOf(values.get("encryption")),
        String.valueOf(values.get("maxActiveDownloads")),
        String.valueOf(values.get("maxActiveSeeds")),
        String.valueOf(values.get("maxActiveTorrents")),
        Boolean.parseBoolean(String.valueOf(values.get("checkForUpdates"))));
  }

  /**
   * Import a blocklist file.
   *
   * @param body {"path": "/path/to/list"}
   * @return JSON envelope with the number of entries
   */
  public String importBlocklist(String body) {
    Object path = JsonResponse.parse(body).get("path");
    if (path == null || String.valueOf(path).isBlank()) {
      return JsonResponse.error("path is required");
    }
    BlocklistPresenter.Outcome outcome = new BlocklistPresenter(services::importBlocklist)
        .importFrom(new File(String.valueOf(path)));
    return outcome.ok() ? JsonResponse.success(Map.of("entries", outcome.entries(), "message", outcome.message()))
        : JsonResponse.error(outcome.message());
  }

  /**
   * Create a torrent.
   *
   * @param body source, output, trackers (array), comment, createdBy, private, pieceSize
   * @return JSON envelope with the info hash and the path written
   */
  @SuppressWarnings("unchecked")
  public String createTorrent(String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    Object trackers = request.get("trackers");
    String trackerText = trackers instanceof List<?> list
        ? String.join("\n", ((List<Object>) list).stream().map(String::valueOf).toList()) : "";
    TorrentCreationPresenter.Result result = TorrentCreationPresenter.create(new TorrentCreationPresenter.Form(
        text(request, "source"), text(request, "output"), trackerText, text(request, "comment"),
        text(request, "createdBy"), Boolean.parseBoolean(text(request, "private")),
        request.containsKey("pieceSize") ? text(request, "pieceSize") : "Auto (recommended)"), (c, t, s) -> { });
    if (!result.ok()) {
      return JsonResponse.error(result.message());
    }
    return JsonResponse.success(Map.of("infoHash", result.infoHash(), "path", new File(text(request, "output"))
        .toString()));
  }

  private static String text(Map<String, Object> request, String key) {
    Object value = request.get(key);
    return value == null ? "" : String.valueOf(value);
  }

  /**
   * Stop every running torrent (they stay in the list).
   *
   * @return JSON envelope with the number stopped
   */
  public String pauseAll() {
    return JsonResponse.success(Map.of("paused", services.sessions().pauseAll()));
  }

  /**
   * Start every stopped torrent again.
   *
   * @return JSON envelope with the number started
   */
  public String resumeAll() {
    return JsonResponse.success(Map.of("resumed", services.sessions().resumeAll()));
  }
}
