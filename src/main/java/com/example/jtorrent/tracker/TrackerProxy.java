package com.example.jtorrent.tracker;

import com.example.jtorrent.core.IPBanlistManager;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;

/** Explicit HTTP forward proxy for tracker traffic only. An invalid setting never selects the default route. */
final class TrackerProxy {
  static final String VARIABLE = "PEERNEXUS_TRACKER_PROXY";
  private static final String HELP = VARIABLE + " requires http://<numeric-IP>:<port> without credentials";

  private TrackerProxy() {
  }

  static Proxy configured() throws TrackerException {
    return parse(System.getenv(VARIABLE));
  }

  static Proxy parse(String setting) throws TrackerException {
    if (setting == null) {
      return null;
    }
    try {
      URI uri = URI.create(setting);
      String host = uri.getHost();
      if (!"http".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getPort() < 1 || uri.getPort() > 65535
          || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
          || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))) {
        throw new TrackerException(HELP);
      }
      if (host.startsWith("[") && host.endsWith("]")) {
        host = host.substring(1, host.length() - 1);
      }
      InetAddress address = IPBanlistManager.literal(host);
      if (address == null || address.isAnyLocalAddress() || address.isMulticastAddress()) {
        throw new TrackerException(HELP);
      }
      return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(address, uri.getPort()));
    } catch (IllegalArgumentException invalid) {
      // URI errors can include credentials. Never include the input in diagnostics.
      throw new TrackerException(HELP);
    }
  }

  static HttpURLConnection open(URI target, Proxy proxy) throws IOException {
    var url = target.toURL();
    return (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
  }
}
