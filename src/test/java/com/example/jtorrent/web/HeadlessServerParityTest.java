package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.util.Json;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What the desktop application does, the headless server does over REST: every subsystem runs and every action exists. */
@Timeout(120)
class HeadlessServerParityTest {

    private static final Set<String> SUBSYSTEMS = Set.of("rest", "websocket", "statsTicker", "streaming",
            "peerListener", "queue");

    @TempDir
    Path tempDir;

    private HeadlessServer server;
    private FakeHttpTracker tracker;
    private String hash;
    private Path configFile;
    private int initialStatsListeners;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        initialStatsListeners = statsListeners();
        tracker = new FakeHttpTracker().withInterval(1800);
        Config config = new Config();
        config.setWebPort(0);
        config.setWebSocketPort(0);
        config.setStreamPort(0);
        config.setWebPassword("secret");
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(tempDir.resolve("state").toString());
        config.setDownloadDirectory(tempDir.resolve("downloads").toString());
        configFile = tempDir.resolve("config.json");
        server = new HeadlessServer(config, new ConfigStore(configFile), null, "127.0.0.1");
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
                && server.getWebServer().getPort() > 0 && server.subsystems().values().stream().allMatch(v -> v));
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("t")), 2, 32768,
                tracker.announceUrl());
        hash = fixture.torrent.infoHashHex();
        call("POST", "/api/torrents", "{\"input\": \"" + json(fixture.torrentPath) + "\", \"outputDir\": \""
                + json(tempDir.resolve("out")) + "\"}");
    }

    @AfterEach
    void stop() {
        List<com.example.jtorrent.core.TorrentSession> sessions = new java.util.ArrayList<>(
                server.getSessionManager().getAllSessions());
        server.stop();
        await().atMost(Duration.ofSeconds(30)).until(() -> sessions.stream().noneMatch(
                com.example.jtorrent.core.TorrentSession::isRunning));
        tracker.close();
    }

    private static int statsListeners() {
        return com.example.jtorrent.events.EventBus.getInstance()
                .getSubscriberCount(com.example.jtorrent.events.TransferStatsEvent.class);
    }

    @Test
    @Timeout(600)
    void batchedFileChoicesReachTheSessionInOriginalOrder() throws Exception {
        boolean measure = Boolean.getBoolean("peernexus.measureSelection");
        for (int count : List.of(1, 1000, 10000)) {
            for (int trial = 0; trial < (measure ? 3 : 1); trial++) {
                if (measure && count <= 1000 && trial % 2 == 0) {
                    chooseFiles(count, trial, false);
                }
                chooseFiles(count, trial, true);
                if (measure && count <= 1000 && trial % 2 == 1) {
                    chooseFiles(count, trial, false);
                }
            }
        }
    }

    private void chooseFiles(int count, int trial, boolean batch) throws Exception {
        String name = "selection-" + count + "-" + trial + "-" + batch;
        var files = java.util.stream.IntStream.range(0, count)
                .mapToObj(i -> Map.of("length", 1, "path", List.of("file-" + i))).toList();
        var info = Map.of("name", name, "files", files, "piece length", 16384, "pieces", new byte[20], "private", 1);
        Path torrent = Files.write(tempDir.resolve(name + ".torrent"), com.example.jtorrent.parser.BencodeParser
                .encode(Map.of("announce", tracker.announceUrl(), "info", info)));
        String id = (String) data(call("POST", "/api/torrents", JsonResponse.toJson(Map.of("input", torrent.toString(),
                "chooseFiles", true, "outputDir", tempDir.resolve(name).toString())))).get("hash");
        var session = server.getSessionManager().getSession(id);
        await().atMost(Duration.ofSeconds(30)).until(session::isAwaitingFileSelection);
        String base = "/api/torrents/" + id + "/files/";
        String body = batch ? JsonResponse.toJson(Map.of("expected", "2".repeat(count),
                "priorities", "3" + "0".repeat(count - 1))) : "{}";
        long start = System.nanoTime();
        if (!batch) {
            for (int i = 0; i < count; i++) {
                data(call("PUT", base + i, JsonResponse.toJson(Map.of("priority", i == 0 ? "HIGH" : "SKIP"))));
            }
        }
        data(call("POST", base + "confirm", body));
        long elapsed = System.nanoTime() - start;
        System.out.printf(java.util.Locale.ROOT, "Selection files=%d batch=%s trial=%d requests=%d ms=%.3f%n",
                count, batch, trial, batch ? 1 : count + 1, elapsed / 1e6);
        if (batch) {
            data(call("POST", base + "confirm", body)); // identical retry must not start another download
            var saved = com.example.jtorrent.persistence.DownloadState.load(tempDir.resolve("state/" + id + ".state"));
            assertThat(saved.getFilePriorities()).hasSize(count);
            assertThat(saved.getFilePriority(0)).isEqualTo(3);
            if (count > 1) {
                assertThat(saved.getFilePriority(count - 1)).isZero();
            }
        }
        for (int i = 0; i < count; i++) {
            assertThat(session.getFilePriority(i).level()).isEqualTo(i == 0 ? 3 : 0);
        }
        data(call("DELETE", "/api/torrents/" + id, null));
    }

    @Test
    void shutdownReleasesTheIdleHeapObserver() {
        await().atMost(Duration.ofSeconds(10)).until(() -> statsListeners() > initialStatsListeners);
        server.stop();
        assertThat(statsListeners()).isEqualTo(initialStatsListeners);
    }

    private static String json(Path path) {
        return path.toString().replace("\\", "\\\\");
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        return send(method, path, body, true);
    }

    private HttpResponse<String> send(String method, String path, String body, boolean authenticated) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + path));
        if (authenticated) {
            request.header("Authorization", "Basic "
                    + java.util.Base64.getEncoder().encodeToString("admin:secret".getBytes()));
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> envelope(HttpResponse<String> response) {
        return (Map<String, Object>) Json.parse(response.body());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(HttpResponse<String> response) {
        Map<String, Object> envelope = envelope(response);
        assertThat(envelope).as(response.body()).containsEntry("success", true);
        return (Map<String, Object>) envelope.get("data");
    }

    @Test
    @SuppressWarnings("unchecked")
    void everySubsystemReportsRunningWhileTheServerRunsAndStoppedAfterIt() throws Exception {
        assertThat(server.subsystems().keySet()).isEqualTo(SUBSYSTEMS);
        assertThat(server.subsystems().values()).allMatch(running -> running);

        HttpResponse<String> health = send("GET", "/health", null, false);
        assertThat(health.statusCode()).isEqualTo(200);
        Map<String, Object> body = envelope(health);
        assertThat(body).containsEntry("status", "ok");
        assertThat((Map<String, Object>) body.get("subsystems")).containsOnlyKeys(SUBSYSTEMS.toArray(new String[0]))
                .containsValue(true).doesNotContainValue(false);

        server.stop();

        assertThat(server.subsystems().values()).as("after stop").allMatch(running -> !running);
    }

    @Test
    void healthSaysDegradedWith503WhenASubsystemIsDown() throws Exception {
        Config config = new Config();
        config.setWebPort(0);
        config.setWebSocketPort(0);
        WebServer web = new WebServer(config, mock(RestRouter.class), mock(AuthManager.class), List::of);
        web.setHealth(() -> Map.of("peerListener", false, "rest", true));
        web.start();
        try {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + web.getPort() + "/health")).build(),
                    HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(envelope(response)).containsEntry("status", "degraded");
        } finally {
            web.stop();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void aTorrentCanBeInspectedWithItsFilesTrackersAndPieces() throws Exception {
        Map<String, Object> details = data(call("GET", "/api/torrents/" + hash, null));

        assertThat(details).containsEntry("hash", hash);
        List<Map<String, Object>> files = (List<Map<String, Object>>) details.get("files");
        assertThat(files).hasSize(1);
        assertThat(files.get(0)).containsEntry("path", "payload.bin").containsEntry("size", 65536L)
                .containsEntry("priority", "NORMAL").containsEntry("index", 0L);
        List<Map<String, Object>> trackers = (List<Map<String, Object>>) details.get("trackers");
        assertThat(trackers).extracting(t -> t.get("url")).containsExactly(tracker.announceUrl());
        assertThat((Map<String, Object>) details.get("pieces")).containsEntry("total", 2L)
                .containsEntry("completed", 0L);
        assertThat(envelope(call("GET", "/api/torrents/" + "ab".repeat(20), null))).containsEntry("success", false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFilePriorityCanBeChangedAndBadRequestsAreRefused() throws Exception {
        Map<String, Object> changed = data(call("PUT", "/api/torrents/" + hash + "/files/0", "{\"priority\": \"HIGH\"}"));

        assertThat(changed).containsEntry("priority", "HIGH");
        List<Map<String, Object>> files = (List<Map<String, Object>>) data(call("GET", "/api/torrents/" + hash, null))
                .get("files");
        assertThat(files.get(0)).containsEntry("priority", "HIGH");
        assertThat(envelope(call("PUT", "/api/torrents/" + hash + "/files/0", "{\"priority\": \"BOGUS\"}")))
                .containsEntry("success", false);
        assertThat(envelope(call("PUT", "/api/torrents/" + hash + "/files/9", "{\"priority\": \"LOW\"}")))
                .containsEntry("success", false);
    }

    @Test
    void theSavedPathComesFromTheSessionAndAMissingOrUnknownFileIsRefused() throws Exception {
        com.example.jtorrent.core.TorrentSession session = server.getSessionManager().getSession(hash);
        assertThatThrownBy(() -> session.savedPath(0)).hasMessageContaining("not on disk");
        // no peer will deliver it, so the test stands in for the download
        Files.createDirectories(tempDir.resolve("out"));
        Files.write(tempDir.resolve("out").resolve("payload.bin"), new byte[1]);

        assertThat(session.savedPath(0)).isEqualTo(tempDir.resolve("out").resolve("payload.bin"));
        assertThat(session.savedPath(-1)).isEqualTo(tempDir.resolve("out"));
        // refusals only over HTTP: a success would open a window on the machine that runs the tests
        for (String body : List.of("{\"index\": 1}", "{\"index\": -1}", "{\"index\": 0.5}",
                "{\"index\": \"../x\"}")) {
            assertThat(envelope(call("POST", "/api/torrents/" + hash + "/reveal", body))).as(body)
                    .containsEntry("success", false);
        }
        assertThat(envelope(call("POST", "/api/torrents/" + "ab".repeat(20) + "/reveal", "{}")))
                .containsEntry("success", false);
    }

    @Test
    void anotherComputerCannotOpenAWindowHere() throws Exception {
        String answer = new ManagementController(null).reveal(hash, "{}",
                java.net.InetAddress.getByAddress(new byte[] {10, 0, 0, 9}));

        assertThat(com.example.jtorrent.util.Json.parse(answer).toString()).contains("success=false");
        assertThat(answer).contains("computer that runs PeerNexus");
    }

    @Test
    void anAddressCanBeBannedAndAPeerDisconnectedOverRest() throws Exception {
        Map<String, Object> banned = data(call("POST", "/api/torrents/" + hash + "/peers/ban",
                "{\"ip\": \"203.0.113.9\"}"));

        assertThat(banned).containsKey("closed").containsEntry("saved", true);
        String peers = "/api/torrents/" + hash + "/peers/";
        assertThat(data(call("POST", peers + "ban", JsonResponse.toJson(Map.of("ip", "/[2001:db8::1]")))))
                .containsEntry("saved", true);
        var reopened = new com.example.jtorrent.core.IPBanlistManager(tempDir.resolve("state/banlist.txt"));
        assertThat(reopened.isBanned("2001:db8::1")).isTrue();
        for (String invalid : List.of("localhost", "127.1", "999.0.0.1", "1", "1.2.3.4:1", "[::1]:80")) {
            assertThat(envelope(call("POST", peers + "ban", JsonResponse.toJson(Map.of("ip", invalid)))))
                    .containsEntry("success", false);
        }
        for (Object invalid : List.of(0, -1, 65536, 1.5, "123", 4294967297L)) {
            assertThat(envelope(call("POST", peers + "disconnect",
                    JsonResponse.toJson(Map.of("ip", "127.0.0.1", "port", invalid)))))
                    .containsEntry("success", false);
        }
        for (String invalid : List.of("localhost:80", "1.2.3.4:0", "::1:80", "/[::1]:65536")) {
            assertThat(envelope(call("POST", peers + "disconnect", JsonResponse.toJson(Map.of("address", invalid)))))
                    .containsEntry("success", false);
        }
        for (String stale : List.of("/127.0.0.1:9", "/[2001:db8::1]:65535", "[::1]:1")) {
            assertThat(data(call("POST", peers + "disconnect", JsonResponse.toJson(Map.of("address", stale)))))
                    .containsEntry("disconnected", false);
        }
        assertThat(server.getSessionManager().getBanlist().isBanned(InetAddress.getByName("203.0.113.9"))).isTrue();
        Map<String, Object> disconnected = data(call("POST", "/api/torrents/" + hash + "/peers/disconnect",
                "{\"address\": \"203.0.113.10:6881\"}"));
        assertThat(disconnected).containsEntry("disconnected", false);
        assertThat(envelope(call("POST", "/api/torrents/" + hash + "/peers/ban", "{}"))).containsEntry("success", false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void allSettingsCanBeReadAndChangedWithTheSameValidationAsTheDialog() throws Exception {
        Map<String, Object> settings = data(call("GET", "/api/settings", null));
        var fields = java.util.Arrays.stream(com.example.jtorrent.app.SettingsPresenter.Form.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();
        assertThat(settings.keySet()).containsExactlyInAnyOrderElementsOf(fields);
        assertThat(settings).containsKeys("port", "maxUploadKBps", "dhtEnabled", "encryption", "maxActiveDownloads",
                "logLevel").doesNotContainKey("webPassword");

        Map<String, Object> saved = data(call("PUT", "/api/settings", "{\"maxUploadKBps\": \"250\", \"logLevel\": \"DEBUG\"}"));
        assertThat(saved).containsEntry("ok", true);
        assertThat(server.getSessionManager().getConfig().getMaxUploadBytesPerSec()).isEqualTo(250 * 1024L);
        assertThat(Files.readString(configFile)).contains("\"maxUploadKBps\": 250");

        HttpResponse<String> invalid = call("PUT", "/api/settings", "{\"port\": \"99999\"}");
        Map<String, Object> refused = envelope(invalid);
        assertThat(refused).containsEntry("success", false);
        assertThat((Map<String, Object>) refused.get("errors")).containsKey("port");
        assertThat(server.getSessionManager().getConfig().getMaxUploadBytesPerSec()).as("unchanged").isEqualTo(250 * 1024L);
    }

    @Test
    void aBlocklistCanBeImported() throws Exception {
        Path list = tempDir.resolve("blocklist.txt");
        Files.writeString(list, "Test range:198.51.100.1-198.51.100.20\n");

        Map<String, Object> imported = data(call("POST", "/api/blocklist", "{\"path\": \"" + json(list) + "\"}"));

        assertThat(imported).containsEntry("entries", 1L);
        assertThat(server.getSessionManager().getBanlist().isBanned(InetAddress.getByName("198.51.100.7"))).isTrue();
        assertThat(envelope(call("POST", "/api/blocklist", "{\"path\": \"" + json(tempDir.resolve("missing")) + "\"}")))
                .containsEntry("success", false);
    }

    @Test
    void aTorrentCanBeCreatedOverRestAndTheFileIsValid() throws Exception {
        Path source = Files.createDirectories(tempDir.resolve("share"));
        Files.write(source.resolve("a.bin"), new byte[40_000]);
        Path output = tempDir.resolve("share.torrent");

        Map<String, Object> created = data(call("POST", "/api/torrents/create", "{\"source\": \"" + json(source)
                + "\", \"output\": \"" + json(output) + "\", \"trackers\": [\"http://t.example/announce\"], "
                + "\"comment\": \"made over rest\", \"private\": true, \"pieceSize\": \"32 KB\"}"));

        TorrentFile torrent = TorrentFile.parse(output.toFile());
        assertThat(created).containsEntry("infoHash", torrent.infoHashHex().toUpperCase())
                .containsEntry("path", output.toString());
        assertThat(torrent.totalLength()).isEqualTo(40_000);
        assertThat(torrent.isPrivate()).isTrue();
        assertThat(envelope(call("POST", "/api/torrents/create", "{\"source\": \"\", \"output\": \"x\"}")))
                .containsEntry("success", false);
    }

    @Test
    void everyTorrentCanBePausedAndResumedAtOnce() throws Exception {
        call("POST", "/api/torrents/" + hash + "/start", null);
        await().atMost(Duration.ofSeconds(30)).until(() -> server.getSessionManager().getSession(hash).isRunning());

        Map<String, Object> paused = data(call("POST", "/api/torrents/pause-all", null));
        assertThat(paused).containsEntry("paused", 1L);
        await().atMost(Duration.ofSeconds(30)).until(() -> !server.getSessionManager().getSession(hash).isRunning());

        Map<String, Object> resumed = data(call("POST", "/api/torrents/resume-all", null));
        assertThat(resumed).containsEntry("resumed", 1L);
    }
}
