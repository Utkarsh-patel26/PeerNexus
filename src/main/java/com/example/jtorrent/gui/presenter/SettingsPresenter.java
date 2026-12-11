package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.logging.LoggingSettings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The settings dialog without JavaFX: shows the shared configuration, validates what the user typed, and only when every
 * field is valid saves it to the settings file, stores it in the shared configuration and applies it to what is running.
 */
public final class SettingsPresenter {

  /** The settings as the dialog shows them (text as typed, in the units of the dialog). */
  public record Form(String port, String maxPeers, String connectionTimeoutSeconds, boolean upnpEnabled,
      String maxUploadKBps, String maxDownloadKBps, String uploadSlots, boolean dhtEnabled, String dhtPort,
      String bootstrapNodes, String downloadDirectory, String stateDirectory, boolean autoStart,
      boolean seedAfterComplete, String logLevel, String logFile, String pieceTimeoutSeconds,
      String requestQueueSize, String streamPort, String encryption, boolean closeToTray,
      String maxActiveDownloads, String maxActiveSeeds, String maxActiveTorrents) {
  }

  /**
   * Outcome of applying the form.
   *
   * @param ok true if the settings were saved and applied
   * @param errors message per invalid field (empty when ok), keyed by the field's name
   * @param message summary for the status line
   */
  public record Result(boolean ok, Map<String, String> errors, String message) {
  }

  private final AppServices services;

  public SettingsPresenter(AppServices services) {
    this.services = services;
  }

  /**
   * The current settings, as the dialog shows them.
   *
   * @return form
   */
  public Form load() {
    Config c = services.config();
    return new Form(String.valueOf(c.getPort()), String.valueOf(c.getMaxPeers()),
        String.valueOf(c.getConnectionTimeoutMs() / 1000), c.isUpnpEnabled(),
        String.valueOf(c.getMaxUploadBytesPerSec() / 1024), String.valueOf(c.getMaxDownloadBytesPerSec() / 1024),
        String.valueOf(c.getUploadSlots()), c.isDhtEnabled(), String.valueOf(c.getDhtPort()),
        String.join("\n", c.getDhtBootstrapNodes()), c.getDownloadDirectory(), c.getStateDirectory(), c.isAutoStart(),
        c.isSeedAfterComplete(), c.getLogLevel(), c.getLogFile() == null ? "" : c.getLogFile(),
        String.valueOf(c.getPieceTimeout() / 1000), String.valueOf(c.getRequestQueueSize()),
        String.valueOf(c.getStreamPort()), c.getEncryption().id(), c.isCloseToTray(),
        String.valueOf(c.getMaxActiveDownloads()), String.valueOf(c.getMaxActiveSeeds()),
        String.valueOf(c.getMaxActiveTorrents()));
  }

  /**
   * Validate the form and, if it is valid, save and apply it. Nothing changes when any field is invalid or the file
   * cannot be written.
   *
   * @param form what the user entered
   * @return outcome
   */
  public Result apply(Form form) {
    Map<String, String> errors = new LinkedHashMap<>();
    Config updated = services.config().copy();

    updated.setPort(number(errors, "port", "Port", form.port(), 1024, 65535, updated.getPort()));
    updated.setMaxPeers(number(errors, "maxPeers", "Max peers", form.maxPeers(), 1, 1000, updated.getMaxPeers()));
    updated.setConnectionTimeoutMs(1000 * number(errors, "connectionTimeout", "Connection timeout",
        form.connectionTimeoutSeconds(), 1, 300, updated.getConnectionTimeoutMs() / 1000));
    updated.setUpnpEnabled(form.upnpEnabled());
    updated.setMaxUploadBytesPerSec(1024L * number(errors, "maxUpload", "Max upload", form.maxUploadKBps(), 0,
        10_000_000, (int) (updated.getMaxUploadBytesPerSec() / 1024)));
    updated.setMaxDownloadBytesPerSec(1024L * number(errors, "maxDownload", "Max download", form.maxDownloadKBps(), 0,
        10_000_000, (int) (updated.getMaxDownloadBytesPerSec() / 1024)));
    updated.setUploadSlots(number(errors, "uploadSlots", "Upload slots", form.uploadSlots(), 1, 100,
        updated.getUploadSlots()));
    updated.setDhtEnabled(form.dhtEnabled());
    updated.setDhtPort(number(errors, "dhtPort", "DHT port", form.dhtPort(), 1, 65535, updated.getDhtPort()));
    List<String> nodes = bootstrapNodes(errors, form.bootstrapNodes(), form.dhtEnabled());
    if (nodes != null) {
      updated.setDhtBootstrapNodes(nodes);
    }
    updated.setDownloadDirectory(required(errors, "downloadDirectory", "Download directory", form.downloadDirectory(),
        updated.getDownloadDirectory()));
    updated.setStateDirectory(required(errors, "stateDirectory", "State directory", form.stateDirectory(),
        updated.getStateDirectory()));
    updated.setAutoStart(form.autoStart());
    updated.setCloseToTray(form.closeToTray());
    updated.setSeedAfterComplete(form.seedAfterComplete());
    try {
      updated.setLogLevel(LoggingSettings.parseLevel(form.logLevel()).name());
    } catch (IllegalArgumentException e) {
      errors.put("logLevel", "Log level must be one of TRACE, DEBUG, INFO, WARN, ERROR");
    }
    String logFile = form.logFile() == null ? "" : form.logFile().trim();
    updated.setLogFile(logFile.isEmpty() ? null : logFile);
    updated.setPieceTimeout(1000 * number(errors, "pieceTimeout", "Piece timeout", form.pieceTimeoutSeconds(), 1, 3600,
        updated.getPieceTimeout() / 1000));
    updated.setRequestQueueSize(number(errors, "requestQueueSize", "Request queue size", form.requestQueueSize(), 1,
        500, updated.getRequestQueueSize()));
    updated.setMaxActiveDownloads(number(errors, "maxActiveDownloads", "Active downloads", form.maxActiveDownloads(), 0,
        1000, updated.getMaxActiveDownloads()));
    updated.setMaxActiveSeeds(number(errors, "maxActiveSeeds", "Active seeds", form.maxActiveSeeds(), 0, 1000,
        updated.getMaxActiveSeeds()));
    updated.setMaxActiveTorrents(number(errors, "maxActiveTorrents", "Active torrents", form.maxActiveTorrents(), 0,
        1000, updated.getMaxActiveTorrents()));
    updated.setStreamPort(number(errors, "streamPort", "Stream port", form.streamPort(), 0, 65535,
        updated.getStreamPort()));

    try {
      updated.setEncryption(com.example.jtorrent.encryption.EncryptionMode.parse(form.encryption()));
    } catch (IllegalArgumentException e) {
      errors.put("encryption", "Encryption must be one of disabled, enabled, forced");
    }

    if (!errors.isEmpty()) {
      return new Result(false, errors, "Fix the highlighted settings");
    }

    int previousStreamPort = services.config().getStreamPort();
    try {
      services.restartStreaming(updated.getStreamPort());
    } catch (Exception e) {
      errors.put("streamPort", "Cannot listen on port " + updated.getStreamPort() + ": " + e.getMessage());
      return new Result(false, errors, "Fix the highlighted settings");
    }
    try {
      services.store().save(updated);
    } catch (IOException e) {
      try {
        services.restartStreaming(previousStreamPort);
      } catch (Exception ignored) {
        // the old stream server keeps running if the old port cannot be reopened
      }
      return new Result(false, Map.of(), "Could not save the settings: " + e.getMessage());
    }
    services.config().copyFrom(updated);
    services.applyRuntimeSettings();
    return new Result(true, Map.of(), "Settings saved to " + services.store().file().toAbsolutePath());
  }

  private static int number(Map<String, String> errors, String key, String label, String text, int min, int max,
      int unchanged) {
    try {
      long value = Long.parseLong(text == null ? "" : text.trim());
      if (value < min || value > max) {
        errors.put(key, label + " must be between " + min + " and " + max);
        return unchanged;
      }
      return (int) value;
    } catch (NumberFormatException e) {
      errors.put(key, label + " must be a whole number");
      return unchanged;
    }
  }

  private static String required(Map<String, String> errors, String key, String label, String text, String unchanged) {
    if (text == null || text.isBlank()) {
      errors.put(key, label + " must not be empty");
      return unchanged;
    }
    return text.trim();
  }

  private static List<String> bootstrapNodes(Map<String, String> errors, String text, boolean required) {
    List<String> nodes = new ArrayList<>();
    for (String line : (text == null ? "" : text).split("\\R")) {
      String node = line.trim();
      if (node.isEmpty()) {
        continue;
      }
      int colon = node.lastIndexOf(':');
      boolean valid = colon > 0 && colon < node.length() - 1;
      if (valid) {
        try {
          int port = Integer.parseInt(node.substring(colon + 1));
          valid = port >= 1 && port <= 65535;
        } catch (NumberFormatException e) {
          valid = false;
        }
      }
      if (!valid) {
        errors.put("bootstrapNodes", "Bootstrap node \"" + node + "\" must look like host:port");
        return null;
      }
      nodes.add(node);
    }
    if (nodes.isEmpty() && required) {
      errors.put("bootstrapNodes", "Add at least one bootstrap node, or switch DHT off");
      return null;
    }
    return nodes;
  }
}
