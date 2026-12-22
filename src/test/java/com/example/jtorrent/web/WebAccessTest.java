package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.config.Config;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the browser interface needs from the daemon, on the loopback only: the page itself from the same address as
 * the API, and an API and event stream that a web page from another site cannot use.
 */
@Timeout(60)
class WebAccessTest {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @TempDir
    Path tmp;

    private WebServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private WebServer start(String password, Path ui) throws IOException {
        Config config = mock(Config.class);
        when(config.getWebPort()).thenReturn(0);
        when(config.getWebSocketPort()).thenReturn(0);
        StatsController stats = mock(StatsController.class);
        when(stats.getStats()).thenReturn(JsonResponse.success(Map.of("totalTorrents", 0)));
        RestRouter router = new RestRouter(mock(TorrentController.class), mock(PeerController.class), stats);
        server = new WebServer(config, router, new AuthManager(password));
        server.setBindAddress("127.0.0.1");
        if (ui != null) {
            server.setUiDirectory(ui);
        }
        server.start();
        return server;
    }

    private HttpResponse<String> get(String path, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + path))
                .timeout(Duration.ofSeconds(10)).GET();
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private Path site() throws IOException {
        Path ui = Files.createDirectories(tmp.resolve("ui"));
        Files.writeString(ui.resolve("index.html"), "<!doctype html><title>PeerNexus</title><div id=app></div>");
        Files.createDirectories(ui.resolve("assets"));
        Files.writeString(ui.resolve("assets/app-1a2b3c.js"), "console.log('x')");
        Files.writeString(ui.resolve("assets/app-1a2b3c.css"), "body{margin:0}");
        Files.write(ui.resolve("assets/font.woff2"), new byte[] {1, 2, 3});
        Files.writeString(tmp.resolve("secret.txt"), "not for the web");
        return ui;
    }

    // ---- the page ----

    @Test
    void servesThePageAndItsFilesWithTheRightTypes() throws Exception {
        start("", site());

        HttpResponse<String> index = get("/");
        assertThat(index.statusCode()).isEqualTo(200);
        assertThat(index.body()).contains("PeerNexus");
        assertThat(index.headers().firstValue("Content-Type").orElse("")).startsWith("text/html");
        assertThat(index.headers().firstValue("Cache-Control").orElse("")).isEqualTo("no-cache");

        HttpResponse<String> js = get("/assets/app-1a2b3c.js");
        assertThat(js.headers().firstValue("Content-Type").orElse("")).startsWith("text/javascript");
        assertThat(js.headers().firstValue("Cache-Control").orElse("")).contains("immutable");
        assertThat(get("/assets/app-1a2b3c.css").headers().firstValue("Content-Type").orElse("")).startsWith("text/css");
        assertThat(get("/assets/font.woff2").headers().firstValue("Content-Type").orElse("")).isEqualTo("font/woff2");
    }

    @Test
    void headIncludesTheAssetLengthAndCachingHeadersWithoutSendingItsBody() throws Exception {
        Path ui = site();
        start("", ui);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort()
                + "/assets/app-1a2b3c.js")).timeout(Duration.ofSeconds(10))
                .method("HEAD", HttpRequest.BodyPublishers.noBody()).build();

        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValueAsLong("Content-Length")).hasValue(Files.size(ui.resolve("assets/app-1a2b3c.js")));
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("immutable");
        assertThat(response.body()).isEmpty();
    }

    @Test
    void thePageCannotBeFramedOrLoadScriptsFromElsewhere() throws Exception {
        start("", site());

        HttpResponse<String> index = get("/");
        String policy = index.headers().firstValue("Content-Security-Policy").orElse("");
        assertThat(policy).contains("default-src 'self'").contains("frame-ancestors 'none'").doesNotContain("unsafe-eval");
        assertThat(index.headers().firstValue("X-Content-Type-Options").orElse("")).isEqualTo("nosniff");
        assertThat(index.headers().firstValue("Referrer-Policy").orElse("")).isEqualTo("no-referrer");
    }

    @Test
    void anAddressInsideTheAppGetsThePageAndAMissingFileGetsA404() throws Exception {
        start("", site());

        assertThat(get("/torrent/abc/files").body()).contains("PeerNexus");
        assertThat(get("/assets/missing.js").statusCode()).isEqualTo(404);
    }

    @Test
    void anUnknownApiAddressIsAJsonErrorNotThePage() throws Exception {
        start("", site());

        HttpResponse<String> response = get("/api/nothing");
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("\"success\":false").doesNotContain("<div");
    }

    @Test
    void noWayOfAskingForAFileOutsideTheFolder() throws Exception {
        start("", site());

        for (String path : new String[] {"/../secret.txt", "/%2e%2e/secret.txt", "/..%5Csecret.txt", "/assets/../../secret.txt",
                "/%2e%2e%2fsecret.txt", "//etc/passwd", "/C:/Windows/win.ini"}) {
            HttpResponse<String> response = get(path);
            assertThat(response.body()).as(path).doesNotContain("not for the web");
        }
    }

    @Test
    void nothingIsServedWhenNoFolderWasGiven() throws Exception {
        start("", null);

        assertThat(get("/").statusCode()).isEqualTo(404);
    }

    @Test
    void thePageNeedsNoPasswordButTheApiStillDoes() throws Exception {
        start("s3cret", site());

        assertThat(get("/").statusCode()).isEqualTo(200);
        assertThat(get("/api/stats").statusCode()).isEqualTo(401);
        String basic = "Basic " + Base64.getEncoder().encodeToString("admin:s3cret".getBytes(StandardCharsets.UTF_8));
        assertThat(get("/api/stats", "Authorization", basic).statusCode()).isEqualTo(200);
    }

    // ---- a page from another site must not drive the daemon ----

    @Test
    void anotherSitesPageIsRefusedTheApi() throws Exception {
        start("", site());
        int port = server.getPort();

        assertThat(get("/api/stats", "Origin", "http://evil.example").statusCode()).isEqualTo(403);
        assertThat(get("/api/stats", "Origin", "http://127.0.0.1:" + (port + 1)).statusCode()).isEqualTo(403);
        assertThat(get("/api/stats", "Origin", "http://127.0.0.1:" + port).statusCode()).isEqualTo(200);
        assertThat(get("/api/stats").statusCode()).isEqualTo(200);
    }

    @Test
    void aFormPostedFromAnotherSiteIsRefusedAndNothingIsAdded() throws Exception {
        start("", site());
        String url = "http://127.0.0.1:" + server.getPort() + "/api/torrents";

        for (String origin : new String[] {"http://evil.example", "null"}) {
            HttpRequest form = HttpRequest.newBuilder(URI.create(url)).header("Origin", origin)
                    .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("{\"input\":\"x\"}")).build();
            assertThat(HTTP.send(form, HttpResponse.BodyHandlers.ofString()).statusCode()).as(origin).isEqualTo(403);
        }
    }

    @Test
    void aFailureInsideARouteIsAnErrorAnswerNotAClosedConnection() throws Exception {
        Config config = mock(Config.class);
        when(config.getWebPort()).thenReturn(0);
        when(config.getWebSocketPort()).thenReturn(0);
        RestRouter router = mock(RestRouter.class);
        when(router.route(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any())).thenThrow(new IllegalStateException("the share is already listed"));
        server = new WebServer(config, router, new AuthManager(""));
        server.setBindAddress("127.0.0.1");
        server.start();

        HttpRequest post = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + "/api/shares"))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        HttpResponse<String> response = HTTP.send(post, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).contains("\"success\":false").contains("the share is already listed");
    }

    // ---- the event stream ----

    /** Send an upgrade request and return the first line and the headers of the answer. */
    private String upgrade(String origin, String protocol) throws IOException {
        return upgrade(origin, protocol, null);
    }

    private String upgrade(String origin, String protocol, String authorization) throws IOException {
        try (Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), server.getWebSocketPort())) {
            socket.setSoTimeout(5000);
            StringBuilder request = new StringBuilder("GET / HTTP/1.1\r\nHost: 127.0.0.1:" + server.getWebSocketPort() + "\r\n"
                    + "Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
                    + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n");
            if (origin != null) {
                request.append("Origin: ").append(origin).append("\r\n");
            }
            if (protocol != null) {
                request.append("Sec-WebSocket-Protocol: ").append(protocol).append("\r\n");
            }
            if (authorization != null) {
                request.append("Authorization: ").append(authorization).append("\r\n");
            }
            request.append("\r\n");
            socket.getOutputStream().write(request.toString().getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            byte[] buffer = new byte[2048];
            int read = socket.getInputStream().read(buffer);
            return read <= 0 ? "" : new String(buffer, 0, read, StandardCharsets.UTF_8);
        }
    }

    private static String token(String user, String password) {
        return "pn-basic." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void theStreamOpensForTheSamePageAndForClientsThatSendNoOrigin() throws Exception {
        start("", site());

        assertThat(upgrade(null, null)).startsWith("HTTP/1.1 101");
        assertThat(upgrade("http://127.0.0.1:" + server.getPort(), null)).startsWith("HTTP/1.1 101");
    }

    @Test
    void theStreamRefusesAPageFromAnotherSite() throws Exception {
        start("", site());

        assertThat(upgrade("http://evil.example", null)).doesNotStartWith("HTTP/1.1 101").startsWith("HTTP/1.1 403");
    }

    @Test
    void anAnonymousStreamDoesNotSelectAnUnreadableCredentialSubprotocol() throws Exception {
        start("", site());

        assertThat(upgrade(null, "pn-basic.unreadable!")).startsWith("HTTP/1.1 101")
                .doesNotContain("Sec-WebSocket-Protocol:");
    }

    @Test
    void aClientThatIsNotABrowserCanSendTheAuthorizationHeaderOfTheRestApi() throws Exception {
        start("s3cret", site());
        String good = "Basic " + Base64.getEncoder().encodeToString("admin:s3cret".getBytes(StandardCharsets.UTF_8));
        String bad = "Basic " + Base64.getEncoder().encodeToString("admin:nope".getBytes(StandardCharsets.UTF_8));

        assertThat(upgrade(null, null, good)).startsWith("HTTP/1.1 101");
        assertThat(upgrade(null, null, bad)).startsWith("HTTP/1.1 401");
        assertThat(upgrade(null, null, null)).startsWith("HTTP/1.1 401");
    }

    @Test
    void withAPasswordTheStreamNeedsItInTheSubprotocolAndSaysSo() throws Exception {
        start("s3cret", site());
        String origin = "http://127.0.0.1:" + server.getPort();

        assertThat(upgrade(origin, null)).startsWith("HTTP/1.1 401");
        assertThat(upgrade(origin, token("admin", "wrong"))).startsWith("HTTP/1.1 401");
        String ok = upgrade(origin, token("admin", "s3cret"));
        assertThat(ok).startsWith("HTTP/1.1 101").contains("Sec-WebSocket-Protocol: " + token("admin", "s3cret"));
    }
}
