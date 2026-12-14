package com.example.jtorrent.net;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Takes out of a text what a person would not want to attach to a bug report: share links and their keys, secrets in
 * settings, the last part of IP addresses, node ids and the user's own folder names. What is left still shows what
 * happened (which kind of address, which path was used, how long it took).
 */
public final class ReportRedactor {

  private static final Pattern SHARE_LINK = Pattern.compile(
      "(?i)\\b(?:peernexus://\\S+|magnet:\\?\\S+|https?://[^\\s\"']*/s/[A-Za-z2-7]{20,}\\S*)");
  private static final Pattern KEY_PARAMETER = Pattern.compile("(?i)([?&;]k=)[^&\\s\"']+");
  private static final Pattern SECRET_SETTING = Pattern.compile(
      "(?i)(\"?(?:webPassword|password|tlsKeystorePassword|token|secret|apiKey|key)\"?\\s*[:=]\\s*)(\"[^\"]*\"|[^\\s,}]+)");
  private static final Pattern URL_CREDENTIALS = Pattern.compile("(?i)([a-z][a-z0-9+.-]*://)[^/@\\s]+:[^/@\\s]+@");
  private static final Pattern IPV4 = Pattern.compile("\\b(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.\\d{1,3}\\b");
  private static final Pattern IPV6 = Pattern.compile(
      "(?i)(?<![0-9a-f:])((?:[0-9a-f]{1,4}:){3}[0-9a-f]{1,4})(?::[0-9a-f]{0,4}){1,4}(?![0-9a-f:])");
  private static final Pattern NODE_ID = Pattern.compile("(?i)\\b([0-9a-f]{8})[0-9a-f]{56}\\b");

  private ReportRedactor() {
  }

  /**
   * Redact a text.
   *
   * @param text the text, possibly several lines
   * @param homeDirectory the user's home folder, replaced by {@code ~} (null or blank to skip)
   * @return the text without links, keys, secrets, host parts of addresses, node ids or the home folder
   */
  public static String redact(String text, String homeDirectory) {
    if (text == null) {
      return "";
    }
    String out = SHARE_LINK.matcher(text).replaceAll("<share link removed>");
    out = KEY_PARAMETER.matcher(out).replaceAll("$1<removed>");
    out = SECRET_SETTING.matcher(out).replaceAll(match -> {
      Matcher inner = SECRET_SETTING.matcher(match.group());
      inner.find();
      return Matcher.quoteReplacement(inner.group(1) + (inner.group(2).startsWith("\"") ? "\"<removed>\"" : "<removed>"));
    });
    out = URL_CREDENTIALS.matcher(out).replaceAll("$1<credentials removed>@");
    out = IPV4.matcher(out).replaceAll(match -> {
      Matcher m = IPV4.matcher(match.group());
      m.find();
      return m.group(1) + "." + m.group(2) + "." + m.group(3) + ".x";
    });
    out = IPV6.matcher(out).replaceAll(match -> {
      Matcher m = IPV6.matcher(match.group());
      m.find();
      return Matcher.quoteReplacement(m.group(1) + ":x");
    });
    out = NODE_ID.matcher(out).replaceAll("$1...");
    if (homeDirectory != null && !homeDirectory.isBlank()) {
      out = out.replace(homeDirectory, "~").replace(homeDirectory.replace('\\', '/'), "~");
    }
    return out;
  }
}
