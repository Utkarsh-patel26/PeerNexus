package com.example.jtorrent.dht;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.IPBanlistManager;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;

/** The configured bootstrap destinations of one node. Parsing never invokes a name resolver. */
public final class DhtBootstrap {
  private final List<String> entries;
  private final List<InetSocketAddress> nodes;

  DhtBootstrap(List<String> configured) {
    entries = List.copyOf(configured);
    var distinct = new LinkedHashSet<InetSocketAddress>();
    for (String entry : entries) {
      InetSocketAddress address = parse(entry);
      if (address != null) {
        distinct.add(address);
      }
    }
    nodes = List.copyOf(distinct);
  }

  /** Parse host:port, including bracketed IPv6 and the legacy unbracketed form. */
  public static InetSocketAddress parse(String entry) {
    if (entry == null || entry.length() > 270) {
      return null;
    }
    String value = entry.trim();
    int colon = value.lastIndexOf(':');
    if (colon <= 0 || !value.substring(colon + 1).matches("[0-9]{1,5}")) {
      return null;
    }
    int port = Integer.parseInt(value.substring(colon + 1));
    if (port < 1 || port > 65535) {
      return null;
    }
    String host = value.substring(0, colon);
    if (host.startsWith("[") && host.endsWith("]") && host.contains(":")) {
      host = host.substring(1, host.length() - 1);
    }
    if (host.isEmpty() || host.length() > 254 || !host.equals(host.trim())) {
      return null;
    }
    InetAddress literal = IPBanlistManager.literal(host);
    if (literal != null) {
      return literal.isAnyLocalAddress() || literal.isMulticastAddress() ? null : new InetSocketAddress(literal, port);
    }
    if (host.matches("[0-9.]+")) {
      return null;
    }
    String name = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    if (name.length() > 253) {
      return null;
    }
    for (String label : name.split("[.]", -1)) {
      if (!label.matches("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")) {
        return null;
      }
    }
    return InetSocketAddress.createUnresolved(host, port);
  }

  boolean matches(List<String> configured) {
    return entries.equals(configured);
  }

  boolean custom() {
    return !matches(Config.getDefaultBootstrapNodes());
  }

  List<InetSocketAddress> nodes() {
    return nodes;
  }

  /** Reuse warm contacts only with the same bootstrap configuration, without putting hostnames in filenames. */
  Path stateFile(Path base) {
    if (base == null || !custom()) {
      return base;
    }
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (InetSocketAddress node : nodes) {
        digest.update((node.getHostString() + ":" + node.getPort() + "\n").getBytes(StandardCharsets.UTF_8));
      }
      return base.resolveSibling(base.getFileName() + "." + HexFormat.of().formatHex(digest.digest(), 0, 16));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(unavailable);
    }
  }
}
