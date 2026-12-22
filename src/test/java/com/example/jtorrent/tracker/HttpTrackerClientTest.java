package com.example.jtorrent.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.BencodeParser;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HttpTrackerClientTest {

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void announceEnforcesTheBodyLimitWithOrWithoutContentLength(boolean fixedLength) throws Exception {
    byte[] body = BencodeParser.encode(Map.of("padding", new byte[HttpTrackerClient.MAX_RESPONSE_BYTES]));
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/announce", exchange -> {
      try (exchange) {
        exchange.sendResponseHeaders(200, fixedLength ? body.length : 0);
        exchange.getResponseBody().write(body);
      }
    });
    server.start();
    URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/announce");
    try (HttpTrackerClient client = new HttpTrackerClient(uri)) {
      assertThatThrownBy(() -> client.announce(request())).isInstanceOf(TrackerException.class)
          .hasMessageContaining("Tracker response exceeds");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void announceParametersPreserveTheTrackerQueryAndOmitFragments() throws Exception {
    try (HttpTrackerClient client = new HttpTrackerClient(URI.create("http://localhost/announce?key=a%26b#label"))) {
      assertThat(client.buildAnnounceUrl(request())).startsWith("http://localhost/announce?key=a%26b&info_hash=%00")
          .contains("&port=6881", "&event=started").doesNotContain("#");
      assertThat(HttpTrackerClient.urlEncode(new byte[] {'~', 'Z', ' ', '/', (byte) 255}))
          .isEqualTo("~Z%20%2F%FF");
    }
  }

  @Test
  void parsesAtMostOnePeerBudgetPerAddressList() throws Exception {
    int peers = HttpTrackerClient.MAX_PEERS_PER_LIST;
    byte[] compact = new byte[(peers + 2) * 6];
    for (int i = 0; i < compact.length; i += 6) {
      compact[i] = 127;
      compact[i + 3] = 1;
      compact[i + 4] = (byte) (i >>> 8);
      compact[i + 5] = (byte) i;
    }
    byte[] ipv6 = new byte[18];
    ipv6[15] = 1;
    ipv6[17] = 80;
    try (HttpTrackerClient client = new HttpTrackerClient(URI.create("http://localhost/announce"))) {
      AnnounceResponse response = client.parseResponse(BencodeParser.encode(Map.of("peers", compact, "peers6", ipv6)));
      assertThat(response.peers()).hasSize(peers); // One IPv4 entry has port zero. IPv6 uses its own budget.
      assertThat(response.peers().getLast().address().getPort()).isEqualTo(80);
    }
  }

  @Test
  void numericFieldsMustFitThePublishedResponse() throws Exception {
    try (HttpTrackerClient client = new HttpTrackerClient(URI.create("http://localhost/announce"))) {
      byte[] response = BencodeParser.encode(Map.of("interval", (long) Integer.MAX_VALUE + 1));
      assertThatThrownBy(() -> client.parseResponse(response)).isInstanceOf(BencodeException.class)
          .hasMessageContaining("interval");
    }
  }

  @Test
  void dictionaryDoesNotResolvePeerNames() throws Exception {
    var peers = java.util.List.of(Map.of("ip", "localhost", "port", 80L),
        Map.of("ip", "127.0.0.1", "port", 81L), Map.of("ip", "::1", "port", 82L));
    try (var client = new HttpTrackerClient(URI.create("http://127.0.0.1/announce"))) {
      var result = client.parseResponse(BencodeParser.encode(Map.of("peers", peers)));
      assertThat(result.peers()).extracting(peer -> peer.address().getPort()).containsExactly(81, 82);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"udp:///announce", "udp://127.0.0.1:0/", "http:///announce", "http://127.0.0.1:65536/"})
  void malformedDestinationsFailBeforeOpeningSockets(String url) {
    try (TrackerClient client = TrackerClient.create(URI.create(url))) {
      assertThatThrownBy(() -> client.announce(request())).isInstanceOf(TrackerException.class)
          .hasMessageContaining("valid host and port");
    }
  }

  @Test
  void redirectsStayOnTheOriginalTrackerAndStopAtTheLimit() throws Exception {
    var address = new InetSocketAddress("127.0.0.1", 0);
    var origin = HttpServer.create(address, 0);
    var other = HttpServer.create(address, 0);
    var hits = new java.util.concurrent.atomic.AtomicInteger();
    other.createContext("/", exchange -> {
      try (exchange) {
        hits.incrementAndGet();
        exchange.sendResponseHeaders(204, -1);
      }
    });
    byte[] body = BencodeParser.encode(Map.of("interval", 777L));
    origin.createContext("/", exchange -> {
      try (exchange) {
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/ok")) {
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          return;
        }
        String location = switch (path) {
          case "/same" -> "/ok";
          case "/loop" -> "/loop";
          default -> "//127.0.0.1:" + other.getAddress().getPort() + "/other";
        };
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(302, -1);
      }
    });
    origin.start();
    other.start();
    String base = "http://127.0.0.1:" + origin.getAddress().getPort();
    try (var same = new HttpTrackerClient(URI.create(base + "/same"));
         var cross = new HttpTrackerClient(URI.create(base + "/cross"));
         var loop = new HttpTrackerClient(URI.create(base + "/loop"))) {
      assertThat(same.announce(request()).interval()).isEqualTo(777);
      assertThatThrownBy(() -> cross.announce(request())).hasMessageContaining("different destination");
      assertThat(hits.get()).isZero();
      assertThatThrownBy(() -> loop.announce(request())).hasMessageContaining("Too many");
    } finally {
      other.stop(0);
      origin.stop(0);
    }
  }

  private static AnnounceRequest request() {
    return new AnnounceRequest(new byte[20], new byte[20], 6881, 0, 0, 4, AnnounceRequest.Event.STARTED);
  }
}
