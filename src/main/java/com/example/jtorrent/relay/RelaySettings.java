package com.example.jtorrent.relay;

import com.example.jtorrent.util.Json;
import com.example.jtorrent.util.JsonException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Reads a relay's settings from a JSON file, environment variables and command-line options, in that order, so a
 * container can be set up with variables alone and a flag always has the last word.
 *
 * <p>Every setting has a name (for example {@code tcpPort}); its environment variable is {@code PEERNEXUS_RELAY_}
 * followed by the name in upper snake case ({@code PEERNEXUS_RELAY_TCP_PORT}). The password of the TLS keystore is
 * best given by environment variable so it never sits in a file.
 */
public final class RelaySettings {

  /** The setting names, which are also the keys of the file and of the options. */
  public static final java.util.List<String> NAMES = java.util.List.of("bind", "tcpPort", "udpPort", "httpPort",
      "webSocketPort", "tlsKeystore", "tlsKeystorePassword", "trustForwardedFor", "nodeKbps", "globalKbps",
      "sessionMb", "maxSessionsPerNode", "maxSessionsGlobal", "idleSeconds", "registrationsPerIpPerMinute",
      "connectsPerIpPerMinute", "queueFrames", "turnSecret", "turnUrls", "turnTtlSeconds", "liveKitUrl", "liveKitKey",
      "liveKitSecret", "guestDirectory");

  private static final String PREFIX = "PEERNEXUS_RELAY_";

  private RelaySettings() {
  }

  /**
   * The environment variable that sets a setting.
   *
   * @param name the setting name
   * @return the variable name
   */
  public static String environmentVariable(String name) {
    StringBuilder text = new StringBuilder(PREFIX);
    for (char c : name.toCharArray()) {
      if (Character.isUpperCase(c)) {
        text.append('_');
      }
      text.append(Character.toUpperCase(c));
    }
    return text.toString();
  }

  /**
   * Build the relay configuration. Later sources win: file, then environment, then options.
   *
   * @param file the JSON file, or null for none
   * @param env the environment
   * @param options command-line options by setting name, for example tcpPort
   * @return the configuration
   * @throws IOException if the file cannot be read
   * @throws IllegalArgumentException if a setting is unknown or has an unusable value; the message names it
   */
  public static RelayConfig build(Path file, Map<String, String> env, Map<String, String> options)
      throws IOException {
    Map<String, String> values = new LinkedHashMap<>();
    Map<String, String> origin = new LinkedHashMap<>();
    if (file != null) {
      for (Map.Entry<String, String> entry : readFile(file).entrySet()) {
        values.put(entry.getKey(), entry.getValue());
        origin.put(entry.getKey(), "in " + file.getFileName());
      }
    }
    for (String name : NAMES) {
      String variable = environmentVariable(name);
      String value = env.get(variable);
      if (value != null && !value.isBlank()) {
        values.put(name, value.trim());
        origin.put(name, "from " + variable);
      }
    }
    for (Map.Entry<String, String> entry : options.entrySet()) {
      if (!NAMES.contains(entry.getKey())) {
        throw new IllegalArgumentException("Unknown relay option \"" + entry.getKey() + "\"");
      }
      values.put(entry.getKey(), entry.getValue());
      origin.put(entry.getKey(), "on the command line");
    }
    RelayConfig config = RelayConfig.defaults();
    int webSocketPort = config.webSocketPort;
    Path keystore = null;
    String keystorePassword = null;
    boolean trustForwarded = false;
    String turnSecret = "";
    java.util.List<String> turnUrls = java.util.List.of();
    int turnTtl = 3600;
    String liveKitUrl = "";
    String liveKitKey = "";
    String liveKitSecret = "";
    String guestDirectory = "";
    for (Map.Entry<String, String> entry : values.entrySet()) {
      String name = entry.getKey();
      String text = entry.getValue();
      String where = origin.get(name);
      switch (name) {
        case "bind" -> config.bindAddress = text;
        case "tcpPort" -> config.tcpPort = number(name, text, where, 0, 65535);
        case "udpPort" -> config.udpPort = number(name, text, where, 0, 65535);
        case "httpPort" -> config.httpPort = number(name, text, where, 0, 65535);
        case "webSocketPort" -> webSocketPort = number(name, text, where, -1, 65535);
        case "tlsKeystore" -> keystore = Path.of(text);
        case "tlsKeystorePassword" -> keystorePassword = text;
        case "trustForwardedFor" -> trustForwarded = bool(name, text, where);
        case "nodeKbps" -> config.nodeBytesPerSecond = number(name, text, where, 0, 10_000_000) * 125L;
        case "globalKbps" -> config.globalBytesPerSecond = number(name, text, where, 0, 100_000_000) * 125L;
        case "sessionMb" -> config.sessionByteCap = number(name, text, where, 0, 100_000_000) * 1024L * 1024L;
        case "maxSessionsPerNode" -> config.maxSessionsPerNode = number(name, text, where, 0, 1_000_000);
        case "maxSessionsGlobal" -> config.maxSessionsGlobal = number(name, text, where, 0, 10_000_000);
        case "idleSeconds" -> config.idleTimeoutMillis = number(name, text, where, 0, 86_400) * 1000L;
        case "registrationsPerIpPerMinute" ->
            config.registrationsPerIpPerMinute = number(name, text, where, 0, 1_000_000);
        case "connectsPerIpPerMinute" -> config.connectsPerIpPerMinute = number(name, text, where, 0, 1_000_000);
        case "queueFrames" -> config.queueFrames = number(name, text, where, 1, 100_000);
        case "turnSecret" -> turnSecret = text;
        case "turnUrls" -> turnUrls = java.util.Arrays.stream(text.split(",")).map(String::trim)
            .filter(url -> !url.isEmpty()).toList();
        case "turnTtlSeconds" -> turnTtl = number(name, text, where, 60, 86_400);
        case "liveKitUrl" -> liveKitUrl = text;
        case "liveKitKey" -> liveKitKey = text;
        case "liveKitSecret" -> liveKitSecret = text;
        case "guestDirectory" -> guestDirectory = text;
        default -> throw new IllegalArgumentException("Unknown relay setting \"" + name + "\" " + where);
      }
    }
    config.webSocket(webSocketPort, keystore, keystorePassword);
    config.trustForwardedFor(trustForwarded);
    for (String url : turnUrls) {
      if (!url.matches("turns?:[^\\s]+")) {
        throw new IllegalArgumentException("The relay setting turnUrls must list turn: or turns: addresses but has \"" + url + "\"");
      }
    }
    if (turnUrls.isEmpty() != turnSecret.isEmpty()) {
      throw new IllegalArgumentException("The relay settings turnSecret and turnUrls go together: give both or neither");
    }
    config.turn(turnSecret, turnUrls, turnTtl);
    if (liveKitUrl.isEmpty() != (liveKitKey.isEmpty() || liveKitSecret.isEmpty())) {
      throw new IllegalArgumentException("The relay settings liveKitUrl, liveKitKey and liveKitSecret go together: give all three or none");
    }
    if (!liveKitUrl.isEmpty() && !liveKitUrl.matches("wss?://[^\\s]+")) {
      throw new IllegalArgumentException("The relay setting liveKitUrl must be a ws:// or wss:// address but is \"" + liveKitUrl + "\"");
    }
    if (!liveKitSecret.isEmpty() && liveKitSecret.length() < 32) {
      throw new IllegalArgumentException("The relay setting liveKitSecret must be at least 32 characters");
    }
    config.liveKit(liveKitUrl, liveKitKey, liveKitSecret, 600);
    config.guestDirectory(guestDirectory.isEmpty() ? null : Path.of(guestDirectory));
    return config;
  }

  private static Map<String, String> readFile(Path file) throws IOException {
    Object parsed;
    try {
      parsed = Json.parse(Files.readString(file));
    } catch (JsonException e) {
      throw new IllegalArgumentException("The relay settings file " + file.getFileName() + " is not valid JSON: "
          + e.getMessage(), e);
    }
    if (!(parsed instanceof Map<?, ?> map)) {
      throw new IllegalArgumentException("The relay settings file " + file.getFileName()
          + " must be a JSON object");
    }
    Map<String, String> values = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      String name = String.valueOf(entry.getKey());
      if (!NAMES.contains(name)) {
        throw new IllegalArgumentException("Unknown relay setting \"" + name + "\" in " + file.getFileName()
            + "; the settings are " + String.join(", ", NAMES));
      }
      Object value = entry.getValue();
      values.put(name, value instanceof Double d && d == Math.rint(d) ? String.valueOf(d.longValue())
          : String.valueOf(value));
    }
    return values;
  }

  private static int number(String name, String text, String where, long min, long max) {
    long value;
    try {
      value = Long.parseLong(text.trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("The relay setting " + name + " must be a whole number but is \"" + text
          + "\" " + where, e);
    }
    if (value < min || value > max) {
      throw new IllegalArgumentException("The relay setting " + name + " must be between " + min + " and " + max
          + " but is " + value + " " + where);
    }
    return (int) value;
  }

  private static boolean bool(String name, String text, String where) {
    return switch (text.toLowerCase(Locale.ROOT)) {
      case "true", "yes", "1", "on" -> true;
      case "false", "no", "0", "off" -> false;
      default -> throw new IllegalArgumentException("The relay setting " + name + " must be true or false but is \""
          + text + "\" " + where);
    };
  }
}
