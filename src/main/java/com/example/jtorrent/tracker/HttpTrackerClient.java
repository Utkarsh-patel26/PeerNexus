package com.example.jtorrent.tracker;

import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.BencodeParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * HTTP tracker client implementation.
 */
public class HttpTrackerClient implements TrackerClient {

  static final int MAX_RESPONSE_BYTES = 256 * 1024;
  static final int MAX_PEERS_PER_LIST = 1024;
  private static final int MAX_MESSAGE_BYTES = 1024;
  private static final String HEX = "0123456789ABCDEF";
  private final URI trackerUri;
  // For magnet link mode: short timeouts to avoid blocking (5 seconds total)
  private int connectTimeout = 3000; // 3 seconds to connect
  private int readTimeout = 2000; // 2 seconds to read response

  /**
   * Create an HTTP tracker client.
   *
   * @param trackerUri the tracker URI
   */
  public HttpTrackerClient(URI trackerUri) {
    this.trackerUri = trackerUri;
  }

  @Override
  public URI getTrackerUri() {
    return trackerUri;
  }

  @Override
  public void setConnectTimeout(int timeoutMs) {
    this.connectTimeout = timeoutMs;
  }

  @Override
  public void setReadTimeout(int timeoutMs) {
    this.readTimeout = timeoutMs;
  }

  @Override
  public AnnounceResponse announce(AnnounceRequest request) throws TrackerException {
    TrackerClient.checkDestination(trackerUri);
    java.net.Proxy proxy = TrackerProxy.configured();
    URI target = URI.create(buildAnnounceUrl(request));
    for (int redirects = 0; redirects <= 3; redirects++) {
      HttpURLConnection conn = null;
      try {
        conn = TrackerProxy.open(target, proxy);
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(connectTimeout);
        conn.setReadTimeout(readTimeout);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "JTorrent/1.0");
        int status = conn.getResponseCode();
        if (status == 200) {
          AnnounceResponse response = readResponse(conn);
          conn = null; // Fully consumed. Let the HTTP pool reuse the connection.
          return response;
        }
        if (status == 407 && proxy != null) {
          throw new TrackerException("Tracker proxy requires authentication. Configure a local proxy without login");
        }
        String location = conn.getHeaderField("Location");
        if (location == null || !(status == 301 || status == 302 || status == 303 || status == 307 || status == 308)) {
          throw new TrackerException("HTTP error: " + status);
        }
        target = target.resolve(location);
        TrackerClient.checkDestination(target);
        if (!trackerUri.getScheme().equalsIgnoreCase(target.getScheme())
            || !trackerUri.getHost().equalsIgnoreCase(target.getHost())
            || effectivePort(trackerUri) != effectivePort(target)
            || !java.util.Objects.equals(trackerUri.getRawUserInfo(), target.getRawUserInfo())) {
          throw new TrackerException("Tracker redirected to a different destination");
        }
      } catch (IllegalArgumentException e) {
        throw new TrackerException("Invalid tracker redirect");
      } catch (javax.net.ssl.SSLHandshakeException | javax.net.ssl.SSLPeerUnverifiedException e) {
        // Handshake messages may contain remote certificate details or the full tracker address.
        throw new TrackerException("Tracker TLS handshake failed. Check the certificate, hostname and system clock");
      } catch (IOException e) {
        if (proxy != null) {
          throw new TrackerException("Tracker proxy request failed. Check the proxy and retry ("
              + e.getClass().getSimpleName() + ")");
        }
        throw new TrackerException("Failed to connect to tracker: " + e.getMessage(), e);
      } catch (BencodeException e) {
        throw new TrackerException("Failed to parse tracker response: " + e.getMessage(), e);
      } finally {
        if (conn != null) {
          conn.disconnect();
        }
      }
    }
    throw new TrackerException("Too many tracker redirects");
  }

  private static int effectivePort(URI target) {
    return target.getPort() != -1 ? target.getPort() : ("https".equalsIgnoreCase(target.getScheme()) ? 443 : 80);
  }

  private AnnounceResponse readResponse(HttpURLConnection conn) throws IOException, TrackerException, BencodeException {
    if (conn.getContentLengthLong() > MAX_RESPONSE_BYTES) {
      throw new TrackerException("Tracker response exceeds " + MAX_RESPONSE_BYTES + " bytes");
    }
    try (InputStream body = conn.getInputStream()) {
      byte[] responseData = body.readNBytes(MAX_RESPONSE_BYTES + 1);
      if (responseData.length > MAX_RESPONSE_BYTES) {
        throw new TrackerException("Tracker response exceeds " + MAX_RESPONSE_BYTES + " bytes");
      }
      return parseResponse(responseData);
    }
  }

  /**
   * Build the announce URL with query parameters.
   *
   * @param request the announce request
   * @return the full URL string
   */
  String buildAnnounceUrl(AnnounceRequest request) {
    StringBuilder sb = new StringBuilder();
    String tracker = trackerUri.toASCIIString();
    int fragment = tracker.indexOf('#');
    sb.append(tracker, 0, fragment < 0 ? tracker.length() : fragment);

    // Add query separator
    if (trackerUri.getQuery() != null) {
      sb.append("&");
    } else {
      sb.append("?");
    }

    // Add parameters
    sb.append("info_hash=").append(urlEncode(request.infoHash()));
    sb.append("&peer_id=").append(urlEncode(request.peerId()));
    sb.append("&port=").append(request.port());
    sb.append("&uploaded=").append(request.uploaded());
    sb.append("&downloaded=").append(request.downloaded());
    sb.append("&left=").append(request.left());
    sb.append("&compact=1");
    sb.append("&numwant=200");

    if (request.event() != AnnounceRequest.Event.NONE) {
      sb.append("&event=").append(request.event().httpValue());
    }

    return sb.toString();
  }

  /**
   * URL encode a byte array (for info_hash and peer_id).
   *
   * @param data the bytes to encode
   * @return URL encoded string
   */
  static String urlEncode(byte[] data) {
    StringBuilder sb = new StringBuilder();
    for (byte b : data) {
      int unsigned = b & 0xFF;
      if ((unsigned >= 'A' && unsigned <= 'Z')
          || (unsigned >= 'a' && unsigned <= 'z')
          || (unsigned >= '0' && unsigned <= '9')
          || unsigned == '-'
          || unsigned == '_'
          || unsigned == '.'
          || unsigned == '~') {
        sb.append((char) unsigned);
      } else {
        sb.append('%').append(HEX.charAt(unsigned >>> 4)).append(HEX.charAt(unsigned & 0xF));
      }
    }
    return sb.toString();
  }

  /**
   * Parse the bencoded tracker response.
   *
   * @param data the response data
   * @return parsed announce response
   * @throws BencodeException if parsing fails
   */
  AnnounceResponse parseResponse(byte[] data) throws BencodeException {
    BencodeParser parser = new BencodeParser(data);
    Object parsed = parser.parse();

    if (!(parsed instanceof Map<?, ?> dict)) {
      throw new BencodeException("Tracker response must be a dictionary");
    }

    if (dict.containsKey("failure reason")) {
      return new AnnounceResponse(message(dict, "failure reason"));
    }

    // Extract required fields
    int interval = nonnegativeInt(dict, "interval", 1800);
    int minInterval = nonnegativeInt(dict, "min interval", 0);
    int leechers = nonnegativeInt(dict, "incomplete", 0);
    int seeders = nonnegativeInt(dict, "complete", 0);

    // Parse peers
    List<PeerEndpoint> peers = new ArrayList<>();
    if (dict.get("peers") instanceof byte[] peers4) {
      addCompactPeers(peers, peers4, 4);
    } else if (dict.get("peers") instanceof List<?> dictionaries) {
      addDictionaryPeers(peers, dictionaries);
    }
    if (dict.get("peers6") instanceof byte[] peers6) {
      addCompactPeers(peers, peers6, 16);
    }

    // Check for warning
    String warning = dict.containsKey("warning message") ? message(dict, "warning message") : null;
    return new AnnounceResponse(interval, minInterval, leechers, seeders, peers, warning);
  }

  private static int nonnegativeInt(Map<?, ?> dict, String key, int defaultValue) throws BencodeException {
    Object value = dict.get(key);
    if (value == null) {
      return defaultValue;
    }
    if (!(value instanceof Long number) || number < 0 || number > Integer.MAX_VALUE) {
      throw new BencodeException("Invalid tracker field: " + key);
    }
    return number.intValue();
  }

  private static String message(Map<?, ?> dict, String key) throws BencodeException {
    if (!(dict.get(key) instanceof byte[] bytes)) {
      throw new BencodeException("Invalid tracker field: " + key);
    }
    return new String(bytes, 0, Math.min(bytes.length, MAX_MESSAGE_BYTES), StandardCharsets.UTF_8);
  }

  private static void addCompactPeers(List<PeerEndpoint> peers, byte[] data, int ipLength) {
    int stride = ipLength + 2;
    if (data.length % stride != 0) {
      return;
    }
    int end = Math.min(data.length, stride * MAX_PEERS_PER_LIST);
    for (int i = 0; i < end; i += stride) {
      int port = ((data[i + ipLength] & 0xFF) << 8) | (data[i + ipLength + 1] & 0xFF);
      if (port == 0) {
        continue;
      }
      try {
        InetAddress ip = InetAddress.getByAddress(Arrays.copyOfRange(data, i, i + ipLength));
        peers.add(new PeerEndpoint(new InetSocketAddress(ip, port)));
      } catch (UnknownHostException e) {
        throw new IllegalArgumentException("Invalid compact address width", e);
      }
    }
  }

  /**
   * Parse dictionary peer format.
   *
   * @param peers destination for decoded endpoints
   * @param peersList the list of peer dictionaries
   */
  private static void addDictionaryPeers(List<PeerEndpoint> peers, List<?> peersList) {
    int limit = Math.min(peersList.size(), MAX_PEERS_PER_LIST);
    for (int i = 0; i < limit; i++) {
      if (!(peersList.get(i) instanceof Map<?, ?> peer)
          || !(peer.get("ip") instanceof byte[] ipBytes) || ipBytes.length == 0 || ipBytes.length > 253
          || !(peer.get("port") instanceof Long port) || port < 1 || port > 65535) {
        continue;
      }
      InetAddress ip = com.example.jtorrent.core.IPBanlistManager.literal(
          new String(ipBytes, StandardCharsets.US_ASCII));
      if (ip != null) {
        InetSocketAddress address = new InetSocketAddress(ip, port.intValue());
        byte[] peerId = peer.get("peer id") instanceof byte[] id && id.length == 20 ? id : null;
        peers.add(new PeerEndpoint(address, peerId));
      }
    }
  }
}
