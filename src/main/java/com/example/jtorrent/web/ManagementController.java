package com.example.jtorrent.web;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TrackerStatus;
import com.example.jtorrent.gui.presenter.BlocklistPresenter;
import com.example.jtorrent.gui.presenter.FileProgressPresenter;
import com.example.jtorrent.gui.presenter.SettingsPresenter;
import com.example.jtorrent.gui.presenter.TorrentCreationPresenter;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.storage.FilePriority;
import java.io.File;
import java.lang.reflect.RecordComponent;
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

  /**
   * Create the controller.
   *
   * @param services the shared services
   */
  public ManagementController(AppServices services) {
    this.services = services;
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
    out.put("name", torrent != null ? torrent.name() : session.getName());
    out.put("running", session.isRunning());
    out.put("complete", session.isComplete());
    out.put("files", files(session, torrent));
    out.put("trackers", trackers(session, torrent));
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
    TorrentSession session = services.sessions().getSession(hash);
    if (session == null) {
      return JsonResponse.error("Torrent not found");
    }
    if (!session.isAwaitingFileSelection()) {
      return JsonResponse.error("This torrent is not waiting for a choice of files");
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
    int fileIndex = Integer.parseInt(index);
    TorrentFile torrent = services.sessions().torrentFileOf(hash);
    int fileCount = torrent == null ? 0 : Math.max(1, torrent.files().size());
    if (torrent != null && fileIndex >= fileCount) {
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
    Object ip = JsonResponse.parse(body).get("ip");
    if (ip == null || String.valueOf(ip).isBlank()) {
      return JsonResponse.error("ip is required");
    }
    try {
      InetAddress.getByName(String.valueOf(ip));
    } catch (java.net.UnknownHostException e) {
      return JsonResponse.error("Not an IP address: " + ip);
    }
    return JsonResponse.success(Map.of("closed", services.peerControl(session).banPeer(String.valueOf(ip))));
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
    String address = String.valueOf(JsonResponse.parse(body).get("address"));
    int colon = address.lastIndexOf(':');
    if (colon < 1) {
      return JsonResponse.error("address must look like 203.0.113.10:6881");
    }
    try {
      InetSocketAddress peer = new InetSocketAddress(InetAddress.getByName(address.substring(0, colon)),
          Integer.parseInt(address.substring(colon + 1)));
      return JsonResponse.success(Map.of("disconnected", services.peerControl(session).disconnectPeer(peer)));
    } catch (java.net.UnknownHostException | IllegalArgumentException e) {
      return JsonResponse.error("Invalid address: " + address);
    }
  }

  /**
   * All settings of the settings dialog (never the web password).
   *
   * @return JSON envelope
   */
  public String getSettings() {
    return JsonResponse.success(toMap(new SettingsPresenter(services).load()));
  }

  /**
   * Change settings: the fields given replace the current ones, then the same validation as the dialog runs and
   * nothing changes unless every field is valid.
   *
   * @param body JSON object with any of the settings
   * @return JSON envelope; on invalid fields {@code errors} names each one
   */
  public String putSettings(String body) {
    SettingsPresenter presenter = new SettingsPresenter(services);
    SettingsPresenter.Form current = presenter.load();
    Map<String, Object> changes = JsonResponse.parse(body);
    Map<String, Object> merged = toMap(current);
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
    try {
      for (RecordComponent component : SettingsPresenter.Form.class.getRecordComponents()) {
        map.put(component.getName(), component.getAccessor().invoke(form));
      }
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
    return map;
  }

  private static SettingsPresenter.Form form(Map<String, Object> values) {
    RecordComponent[] components = SettingsPresenter.Form.class.getRecordComponents();
    Object[] args = new Object[components.length];
    Class<?>[] types = new Class<?>[components.length];
    for (int i = 0; i < components.length; i++) {
      types[i] = components[i].getType();
      Object value = values.get(components[i].getName());
      args[i] = types[i] == boolean.class ? Boolean.parseBoolean(String.valueOf(value)) : String.valueOf(value);
    }
    try {
      return SettingsPresenter.Form.class.getDeclaredConstructor(types).newInstance(args);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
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
