package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The page a browser opens from a room link: what the relay serves for it, and what it refuses to. */
@Timeout(60)
class GuestSiteTest {

  @TempDir
  Path tempDir;

  private RelayServer server;

  @AfterEach
  void stop() {
    if (server != null) {
      server.close();
    }
  }

  private Path site() throws Exception {
    Path dir = Files.createDirectories(tempDir.resolve("guest"));
    Files.writeString(dir.resolve("guest.html"), "<!doctype html><html data-livekit=\"auto\"><title>guest</title>");
    Files.writeString(dir.resolve("favicon.svg"), "<svg/>");
    Files.writeString(dir.resolve("guest.js"), "console.log('guest');");
    Files.writeString(dir.resolve("guest.css"), "body{}");
    Files.writeString(dir.resolve("secret.txt"), "not a page file");
    Files.writeString(tempDir.resolve("outside.js"), "outside");
    return dir;
  }

  private HttpResponse<String> get(int port, String path) throws Exception {
    return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
        .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void aRoomAddressGetsThePageAndItsFilesAreServedWithAPolicyThatKeepsOtherScriptsOut() throws Exception {
    GuestSite site = new GuestSite(site());
    GuestSite.Page page = site.find("/r/abcdefghij234567");
    assertThat(page).isNotNull();
    assertThat(page.type()).startsWith("text/html");
    assertThat(page.body()).contains("<title>guest</title>");
    assertThat(site.find("/r/abcdefghij234567/")).isNotNull();
    assertThat(site.find("/guest/guest.js").type()).startsWith("text/javascript");
    assertThat(site.find("/guest/guest.css").type()).startsWith("text/css");
    assertThat(GuestSite.POLICY).contains("script-src 'self'").contains("object-src 'none'").contains("frame-ancestors 'none'");
  }

  @Test
  void anythingThatIsNotAPlainFileOfThePageIsRefused() throws Exception {
    GuestSite site = new GuestSite(site());
    for (String path : new String[] {"/guest/../outside.js", "/guest/..%2Foutside.js", "/guest/%2e%2e/outside.js",
        "/guest/secret.txt", "/guest/nope.js", "/guest/.hidden.js", "/guest/a/b.js", "/guest/", "/guest", "/r/", "/r",
        "/r/has space", "/r/UPPER-1", "/r/abc/def", "/turn/x", "/", null, "/guest/guest.js/../../outside.js"}) {
      assertThat(site.find(path)).as(String.valueOf(path)).isNull();
    }
  }

  @Test
  void withoutAFolderThePageComesFromTheJarAndIsAbsentWhenTheJarHasNone() throws Exception {
    // a build that has run `npm run build:guest` has the page on the classpath, one that has not has nothing to serve
    java.net.URL inJar = GuestSite.class.getResource("/guest/guest.html");
    GuestSite.Page page = new GuestSite(null).find("/r/abcdefg");
    if (inJar == null) {
      assertThat(page).isNull();
    } else {
      assertThat(page).isNotNull();
      assertThat(page.body()).isEqualTo(new String(inJar.openStream().readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  @Test
  void theRelayServesThePageOnItsHttpPortAndOnItsWebSocketPort() throws Exception {
    server = RelayTestSupport.started(RelayConfig.defaults().webSocket(0, null, null).guestDirectory(site()));
    HttpResponse<String> page = get(server.httpPort(), "/r/abcdefghij234567");
    assertThat(page.statusCode()).isEqualTo(200);
    assertThat(page.headers().firstValue("Content-Type").orElse("")).startsWith("text/html");
    assertThat(page.headers().firstValue("Content-Security-Policy").orElse("")).contains("script-src 'self'");
    assertThat(page.headers().firstValue("Referrer-Policy").orElse("")).isEqualTo("no-referrer");
    assertThat(page.body()).contains("guest", "data-livekit=\"off\"");
    HttpResponse<String> icon = get(server.httpPort(), "/guest/favicon.svg");
    assertThat(icon.statusCode()).isEqualTo(200);
    assertThat(icon.headers().firstValue("Content-Type")).contains("image/svg+xml");
    assertThat(icon.body()).isEqualTo("<svg/>");
    assertThat(get(server.httpPort(), "/guest/guest.js").body()).contains("console.log");
    assertThat(get(server.httpPort(), "/guest/secret.txt").statusCode()).isEqualTo(404);
    assertThat(get(server.httpPort(), "/guest/..%2foutside.js").statusCode()).isEqualTo(404);
    assertThat(get(server.httpPort(), "/healthz").body()).isEqualTo("ok\n");

    // the same on the WebSocket port, which is where a reverse proxy sends a browser's first GET
    try (Socket socket = new Socket("127.0.0.1", server.webSocketPort())) {
      OutputStream out = socket.getOutputStream();
      out.write("GET /r/abcdefghij234567 HTTP/1.1\r\nHost: x\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
      out.flush();
      InputStream in = socket.getInputStream();
      String answer = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      assertThat(answer).startsWith("HTTP/1.1 200 OK").contains("Content-Security-Policy: default-src 'self'")
          .contains("Content-Type: text/html").contains("<title>guest</title>");
      int declared = Integer.parseInt(answer.replaceAll("(?s).*Content-Length: (\\d+).*", "$1"));
      assertThat(answer.substring(answer.indexOf("\r\n\r\n") + 4).getBytes(StandardCharsets.UTF_8)).hasSize(declared);
    }
  }

  @Test
  void theGuestFolderIsASettingOfTheRelay() throws Exception {
    Path dir = site();
    RelayConfig config = RelaySettings.build(null, java.util.Map.of("PEERNEXUS_RELAY_GUEST_DIRECTORY", dir.toString()),
        java.util.Map.of());
    assertThat(config).isNotNull();
    server = RelayTestSupport.started(config.webSocket(0, null, null));
    assertThat(get(server.httpPort(), "/r/abcdefghij234567").statusCode()).isEqualTo(200);
  }
}
