package com.example.jtorrent.core;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.DiagnosticDump;
import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.util.BuildInfo;
import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Everything a bug report needs: system, configuration, running torrents, metrics and the tail of the log. The web
 * password is never included. One implementation serves the GUI (Help, Save diagnostics), the CLI ({@code debug dump})
 * and {@code GET /api/diagnostics}.
 */
public final class DiagnosticReport {

  private static final int LOG_LINES = 200;

  private DiagnosticReport() {
  }

  /**
   * Build the dump text.
   *
   * @param reason why the dump is made
   * @param manager the running torrents, null if none are running (CLI)
   * @param config settings in effect
   * @param metrics counters to include
   * @param logFile the log file to take the last lines from, null if none
   * @param systemProperty source of system properties
   * @return the text, with the web password removed
   */
  public static String render(String reason, TorrentSessionManager manager, Config config,
      PerformanceMetrics metrics, Path logFile, Function<String, String> systemProperty) {
    Map<String, Object> context = new LinkedHashMap<>();
    context.put("Version", BuildInfo.version());
    String password = config.getWebPassword();
    context.put("webPassword", password == null || password.isEmpty() ? "(not set)" : "***");
    context.put("Configuration", config.toJson());
    context.put("Torrents", torrents(manager));
    refreshGauges(manager, metrics);
    context.put("Metrics", Json.write(metrics.toMap()));
    context.put("Recent log", recentLog(logFile));
    String text = DiagnosticDump.render(reason, context, systemProperty);
    return password == null || password.isEmpty() ? text : text.replace(password, "***");
  }

  /**
   * Write the dump to a file.
   *
   * @param dir directory for the file (created)
   * @param reason why the dump is made, part of the file name
   * @param manager the running torrents, may be null
   * @param config settings in effect
   * @param metrics counters to include
   * @param logFile the log file to take the last lines from, may be null
   * @return the file written
   * @throws IOException if it cannot be written
   */
  public static Path write(Path dir, String reason, TorrentSessionManager manager, Config config,
      PerformanceMetrics metrics, Path logFile) throws IOException {
    String text = render(reason, manager, config, metrics, logFile, System::getProperty);
    Files.createDirectories(dir);
    Path file = dir.resolve("diagnostic-dump_" + reason + "_"
        + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS"))
        + ".txt");
    Files.writeString(file, text, StandardCharsets.UTF_8);
    return file;
  }

  /**
   * Set the gauges that describe the present (torrents, peers, rates) from the running sessions.
   *
   * @param manager the sessions, null if none
   * @param metrics where the gauges go
   */
  public static void refreshGauges(TorrentSessionManager manager, PerformanceMetrics metrics) {
    Collection<TorrentSession> sessions = manager == null ? List.of() : manager.getAllSessions();
    metrics.setGauge(PerformanceMetrics.ACTIVE_TORRENTS, sessions.stream().filter(TorrentSession::isRunning).count());
    metrics.setGauge(PerformanceMetrics.ACTIVE_PEERS,
        sessions.stream().mapToLong(TorrentSession::getConnectedPeerCount).sum());
    metrics.setGauge(PerformanceMetrics.PENDING_REQUESTS,
        sessions.stream().mapToLong(TorrentSession::getPendingRequestCount).sum());
    metrics.setGauge(PerformanceMetrics.DOWNLOAD_RATE_BPS,
        sessions.stream().mapToLong(TorrentSession::getDownloadRateBytesPerSec).sum());
    metrics.setGauge(PerformanceMetrics.UPLOAD_RATE_BPS,
        sessions.stream().mapToLong(TorrentSession::getUploadRateBytesPerSec).sum());
  }

  private static String torrents(TorrentSessionManager manager) {
    Collection<TorrentSession> sessions = manager == null ? List.of() : manager.getAllSessions();
    if (sessions.isEmpty()) {
      return "none running";
    }
    StringBuilder out = new StringBuilder();
    for (TorrentSession session : sessions) {
      String hash = manager.hashOf(session);
      out.append(session.getName() == null ? hash : session.getName()).append(" [").append(hash).append("] ")
          .append(session.isComplete() ? "complete" : session.isRunning() ? "running" : "stopped")
          .append(", peers=").append(session.getConnectedPeerCount())
          .append(", down=").append(session.getDownloadRateBytesPerSec()).append(" B/s")
          .append(", up=").append(session.getUploadRateBytesPerSec()).append(" B/s")
          .append(", uploaded=").append(session.getTotalUploadedBytes()).append(" B")
          .append(", verification failures=").append(session.getVerificationFailures()).append('\n');
    }
    return out.toString().stripTrailing();
  }

  private static String recentLog(Path logFile) {
    if (logFile == null || !Files.isRegularFile(logFile)) {
      return "(no log file)";
    }
    try {
      List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
      List<String> tail = new ArrayList<>(lines.subList(Math.max(0, lines.size() - LOG_LINES), lines.size()));
      return "\n" + String.join("\n", tail);
    } catch (IOException e) {
      return "(cannot read " + logFile + ": " + e.getMessage() + ")";
    }
  }
}
