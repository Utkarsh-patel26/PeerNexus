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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The queue over REST: four torrents with two active downloads allowed, the Queued state, and reordering. */
@Timeout(120)
class HeadlessServerQueueTest {

    @TempDir
    Path tempDir;

    private HeadlessServer server;
    private Thread runner;
    private FakeHttpTracker tracker;
    private final HttpClient client = HttpClient.newHttpClient();
    private final List<String> hashes = new ArrayList<>();

    @BeforeEach
    void start() throws Exception {
        tracker = new FakeHttpTracker().withInterval(1800);
        Config config = new Config();
        config.setWebPort(0);
        config.setWebSocketPort(0);
        config.setStreamPort(0);
        config.setWebPassword("secret");
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setMaxActiveDownloads(2);
        config.setStateDirectory(tempDir.resolve("state").toString());
        server = new HeadlessServer(config, new ConfigStore(tempDir.resolve("config.json")), null, "127.0.0.1");
        runner = new Thread(() -> {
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
        for (int i = 0; i < 4; i++) {
            Path dir = Files.createDirectories(tempDir.resolve("t" + i));
            TorrentFixture fixture = TorrentFixture.create(dir, 2, 32768, tracker.announceUrl(), 100 + i);
            String body = "{\"input\": \"" + fixture.torrentPath.toString().replace("\\", "\\\\")
                    + "\", \"outputDir\": \"" + tempDir.resolve("out" + i).toString().replace("\\", "\\\\") + "\"}";
            call("POST", "/api/torrents", body);
            hashes.add(fixture.torrent.infoHashHex());
            call("POST", "/api/torrents/" + fixture.torrent.infoHashHex() + "/start", null);
        }
    }

    @AfterEach
    void stop() throws InterruptedException {
        server.stop();
        runner.join(30_000);
        assertThat(runner.isAlive()).as("the server thread has ended before the folder is deleted").isFalse();
        tracker.close();
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + path))
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString("admin:secret".getBytes()));
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> torrents() throws Exception {
        Map<String, Object> envelope = (Map<String, Object>) Json.parse(call("GET", "/api/torrents", null).body());
        Map<String, Map<String, Object>> byHash = new java.util.LinkedHashMap<>();
        for (Object item : (List<Object>) envelope.get("data")) {
            Map<String, Object> torrent = (Map<String, Object>) item;
            byHash.put((String) torrent.get("hash"), torrent);
        }
        return byHash;
    }

    private long queuedCount() throws Exception {
        return torrents().values().stream().filter(t -> "QUEUED".equals(t.get("state"))).count();
    }

    @Test
    void withTwoActiveDownloadsAllowedAndFourAddedTwoAreQueuedAndTheFirstTwoRun() throws Exception {
        try {
            await().atMost(Duration.ofSeconds(10)).until(() -> queuedCount() == 2);
        } catch (Exception e) {
            throw new AssertionError(call("GET", "/api/torrents", null).body() + " add: " + hashes);
        }

        Map<String, Map<String, Object>> torrents = torrents();
        assertThat(torrents.get(hashes.get(0)).get("state")).isEqualTo("DOWNLOADING");
        assertThat(torrents.get(hashes.get(1)).get("state")).isEqualTo("DOWNLOADING");
        assertThat(torrents.get(hashes.get(2)).get("state")).isEqualTo("QUEUED");
        assertThat(torrents.get(hashes.get(3)).get("state")).isEqualTo("QUEUED");
        assertThat(torrents.get(hashes.get(3)).get("queuePosition")).isEqualTo(4L);
    }

    @Test
    void movingAQueuedTorrentToTheTopChangesTheOrderAndRaisingTheLimitStartsIt() throws Exception {
        await().atMost(Duration.ofSeconds(30)).until(() -> queuedCount() == 2);

        HttpResponse<String> moved = call("POST", "/api/torrents/" + hashes.get(3) + "/queue", "{\"move\": \"top\"}");
        assertThat(moved.body()).contains("\"success\":true");
        assertThat(torrents().get(hashes.get(3)).get("queuePosition")).isEqualTo(1L);
        assertThat(torrents().get(hashes.get(0)).get("queuePosition")).isEqualTo(2L);

        HttpResponse<String> bad = call("POST", "/api/torrents/" + hashes.get(3) + "/queue", "{\"move\": \"sideways\"}");
        assertThat(bad.body()).contains("Unknown move");

        call("PUT", "/api/settings/queue", "{\"maxActiveDownloads\": 3}");
        await().atMost(Duration.ofSeconds(30)).until(() -> queuedCount() == 1);
        assertThat(torrents().get(hashes.get(3)).get("state")).as("highest priority waiting torrent started first")
                .isEqualTo("DOWNLOADING");
        assertThat(call("GET", "/api/settings/queue", null).body()).contains("\"maxActiveDownloads\":3");
    }
}
