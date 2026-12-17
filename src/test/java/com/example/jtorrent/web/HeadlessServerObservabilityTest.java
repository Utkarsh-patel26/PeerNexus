package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.util.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** GET /api/metrics (JSON or Prometheus text) and GET /api/diagnostics against a running headless server. */
@Timeout(120)
class HeadlessServerObservabilityTest {

    @TempDir
    Path tempDir;

    private HeadlessServer server;
    private FakeHttpTracker tracker;
    private String hash;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        tracker = new FakeHttpTracker().withInterval(1800);
        Config config = new Config();
        config.setWebPort(0);
        config.setWebSocketPort(0);
        config.setStreamPort(0);
        config.setWebPassword("hunter2-secret");
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(tempDir.resolve("state").toString());
        server = new HeadlessServer(config, new ConfigStore(tempDir.resolve("config.json")), null, "127.0.0.1");
        Thread runner = new Thread(() -> {
            try {
                server.start();
            } catch (Exception ignored) {
                // stopped by the test
            }
        }, "headless-runner");
        runner.setDaemon(true);
        runner.start();
        await().atMost(Duration.ofSeconds(30)).until(() -> server.getWebServer().isRunning()
                && server.getWebServer().getPort() > 0);
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("t")), 2, 32768,
                tracker.announceUrl());
        hash = fixture.torrent.infoHashHex();
        call("POST", "/api/torrents", "{\"input\": \"" + fixture.torrentPath.toString().replace("\\", "\\\\")
                + "\", \"outputDir\": \"" + tempDir.resolve("out").toString().replace("\\", "\\\\") + "\"}", true, null);
        call("POST", "/api/torrents/" + hash + "/start", null, true, null);
    }

    @AfterEach
    void stop() {
        server.stop();
        tracker.close();
    }

    private HttpResponse<String> call(String method, String path, String body, boolean authenticated, String accept)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + path));
        if (authenticated) {
            request.header("Authorization", "Basic "
                    + Base64.getEncoder().encodeToString("admin:hunter2-secret".getBytes()));
        }
        if (accept != null) {
            request.header("Accept", accept);
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void metricsAreJsonByDefaultAndShowTheRunningTorrent() throws Exception {
        HttpResponse<String> response = call("GET", "/api/metrics", null, true, null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).contains("json"));
        Map<String, Object> data = (Map<String, Object>) ((Map<String, Object>) Json.parse(response.body())).get("data");
        assertThat(data).containsKeys("counters", "gauges", "histograms");
        assertThat(((Map<String, Object>) data.get("gauges")).get("active.torrents")).isEqualTo(1L);
        assertThat((Map<String, Object>) data.get("gauges")).containsKeys("active.peers", "pending.requests",
                "download.rate.bps", "upload.rate.bps");
    }

    @Test
    void metricsAreAPrometheusTextWhenTextPlainIsAccepted() throws Exception {
        HttpResponse<String> response = call("GET", "/api/metrics", null, true, "text/plain");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v)
                .startsWith("text/plain"));
        assertThat(response.body()).contains("# TYPE peernexus_active_torrents gauge")
                .contains("peernexus_active_torrents 1");
    }

    @Test
    void diagnosticsAreATextDumpWithTheTorrentAndWithoutThePassword() throws Exception {
        HttpResponse<String> response = call("GET", "/api/diagnostics", null, true, null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v)
                .startsWith("text/plain"));
        assertThat(response.body()).contains("JTorrent Diagnostic Dump").contains(hash).contains("webPassword: ***")
                .doesNotContain("hunter2-secret");
    }

    @Test
    void bothEndpointsNeedTheWebPassword() throws Exception {
        assertThat(call("GET", "/api/metrics", null, false, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/api/diagnostics", null, false, null).statusCode()).isEqualTo(401);
    }
}
