package com.example.jtorrent.net;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.util.BuildInfo;
import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** The file {@code doctor --report} writes: everything a person needs to attach to a bug report, redacted. */
public final class DoctorBundle {

  private static final int LOG_LINES = 400;

  private DoctorBundle() {
  }

  /**
   * Write the bundle.
   *
   * @param target the zip file to write
   * @param report the result of the reachability check
   * @param config the settings (secrets are removed from what is written)
   * @param logFile the log file to take the last lines of, or null
   * @param homeDirectory the user's home folder, hidden in everything written
   * @throws IOException if the file cannot be written
   */
  public static void write(Path target, NetworkReport report, Config config, Path logFile, String homeDirectory)
      throws IOException {
    if (target.getParent() != null) {
      Files.createDirectories(target.getParent());
    }
    try (OutputStream file = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(file)) {
      add(zip, "README.txt", "A PeerNexus connectivity report. Share links, keys, passwords, the last part of IP "
          + "addresses, node ids and your home folder were removed. Written " + Instant.now() + "\n", homeDirectory);
      add(zip, "doctor.txt", report.toText(), homeDirectory);
      add(zip, "doctor.json", Json.writePretty(report.toJson()), homeDirectory);
      add(zip, "system.txt", system(), homeDirectory);
      add(zip, "config.json", Json.writePretty(settings(config)), homeDirectory);
      add(zip, "log-tail.txt", tail(logFile), homeDirectory);
    }
  }

  private static void add(ZipOutputStream zip, String name, String text, String home) throws IOException {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(ReportRedactor.redact(text, home).getBytes(StandardCharsets.UTF_8));
    zip.closeEntry();
  }

  private static String system() {
    return "PeerNexus " + BuildInfo.version() + "\nOS: " + System.getProperty("os.name") + " "
        + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")\nJava: "
        + System.getProperty("java.version") + " " + System.getProperty("java.vendor") + "\nProcessors: "
        + Runtime.getRuntime().availableProcessors() + "\nMax heap: " + Runtime.getRuntime().maxMemory() / (1024 * 1024)
        + " MiB\n";
  }

  /** The settings, without folders, files, shared folders and anything secret. */
  @SuppressWarnings("unchecked")
  private static Map<String, Object> settings(Config config) {
    Map<String, Object> all = (Map<String, Object>) Json.parse(config.toJson());
    Map<String, Object> kept = new java.util.LinkedHashMap<>();
    for (Map.Entry<String, Object> entry : all.entrySet()) {
      String key = entry.getKey().toLowerCase(java.util.Locale.ROOT);
      boolean hidden = key.contains("password") || key.contains("secret") || key.contains("token")
          || key.contains("directory") || key.contains("file") || key.contains("sharedroots") || key.contains("dir");
      if (!hidden) {
        kept.put(entry.getKey(), entry.getValue());
      }
    }
    return kept;
  }

  private static String tail(Path logFile) throws IOException {
    if (logFile == null || !Files.isRegularFile(logFile)) {
      return "(no log file is configured)\n";
    }
    List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
    List<String> last = new ArrayList<>(lines.subList(Math.max(0, lines.size() - LOG_LINES), lines.size()));
    return String.join("\n", last) + "\n";
  }
}
