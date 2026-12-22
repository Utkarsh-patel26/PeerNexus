package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.util.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** "My shares" over REST on a running headless server: create, list, limits, pause, remove, and the root check. */
@Timeout(180)
class ShareEndpointTest {

    @TempDir
    Path tempDir;

    private HeadlessServer server;
    private Path allowed;
    private Path outside;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        allowed = Files.createDirectories(tempDir.resolve("allowed"));
        outside = Files.createDirectories(tempDir.resolve("outside"));
        Files.writeString(allowed.resolve("a.txt"), "hello ".repeat(9000), StandardCharsets.UTF_8);
        Files.writeString(outside.resolve("secret.txt"), "secret ".repeat(9000), StandardCharsets.UTF_8);
        Config config = new Config();
        config.setWebPort(0);
        config.setWebSocketPort(0);
        config.setStreamPort(0);
        config.setWebPassword("hunter2-secret");
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(tempDir.resolve("state").toString());
        config.setSharedRoots(List.of(allowed.toString()));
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
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + path));
        request.header("Authorization", "Basic "
                + Base64.getEncoder().encodeToString("admin:hunter2-secret".getBytes(StandardCharsets.UTF_8)));
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String json(Path path) {
        return "{\"path\": \"" + path.toString().replace("\\", "\\\\") + "\"";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(HttpResponse<String> response) {
        return (Map<String, Object>) ((Map<String, Object>) Json.parse(response.body())).get("data");
    }

    @Test
    void invalidPrivacyFlagsNeverCreatePublicShares() throws Exception {
        for (String value : new String[] {"\"true\"", "1", "null"}) {
            String body = json(allowed.resolve("a.txt")) + ",\"private\":" + value + "}";
            assertThat(call("POST", "/api/shares", body).statusCode()).isEqualTo(400);
        }
        assertThat(call("GET", "/api/shares", null).body()).doesNotContain("a.txt");
    }

    @Test
    void invalidCopyLimitsLeaveExistingTermsIntact() throws Exception {
        String body = json(allowed.resolve("a.txt")) + ",\"maxCopies\":3}";
        String path = "/api/shares/" + data(call("POST", "/api/shares", body)).get("id");
        for (String value : new String[] {"4294967296", "2147483648", "-1", "0.5", "\"3\"", "true"}) {
            assertThat(call("PUT", path + "/terms", "{\"maxCopies\":" + value + "}").statusCode()).isEqualTo(400);
        }
        assertThat(data(call("GET", path, null))).containsEntry("maxCopies", 3L);
        assertThat(data(call("PUT", path + "/terms", "{\"maxCopies\":null}"))).containsEntry("maxCopies", 0L);
    }

    @Test
    void invalidDeadlinesCannotSilentlyClearExpiry() throws Exception {
        String date = "2099-01-01T00:00:00Z";
        String body = json(allowed.resolve("a.txt")) + ",\"expiresAt\":\"" + date + "\"}";
        String path = "/api/shares/" + data(call("POST", "/api/shares", body)).get("id");
        for (String value : new String[] {"123", "false", "\" \""}) {
            assertThat(call("PUT", path + "/terms", "{\"expiresAt\":" + value + "}").statusCode()).isEqualTo(400);
        }
        assertThat(data(call("GET", path, null))).containsEntry("expiresAt", date);
        assertThat(data(call("PUT", path + "/terms", "{\"expiresAt\":null}"))).containsEntry("expiresAt", null);
    }

    @Test
    void aFileInsideAnAllowedRootIsSharedListedAndGivesALink() throws Exception {
        HttpResponse<String> created = call("POST", "/api/shares", json(allowed.resolve("a.txt")) + "}");

        assertThat(created.statusCode()).isEqualTo(200);
        Map<String, Object> share = data(created);
        assertThat(share).containsEntry("status", "SHARING").containsEntry("name", "a.txt");
        assertThat((String) share.get("link")).startsWith("peernexus:");
        assertThat(call("GET", "/api/shares", null).body()).contains((String) share.get("id"));
        assertThat(data(call("GET", "/api/shares/" + share.get("id"), null))).containsKeys("peers", "availability",
                "safeToGoOffline", "totalUploaded");
    }

    @Test
    void aPathOutsideTheRootsIsRefusedAndNothingIsShared() throws Exception {
        HttpResponse<String> refused = call("POST", "/api/shares", json(outside.resolve("secret.txt")) + "}");

        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(call("GET", "/api/shares", null).body()).doesNotContain("secret.txt");
    }

    @Test
    void dotDotCannotWalkOutOfARoot() throws Exception {
        String sneaky = allowed + "/../outside/secret.txt";

        HttpResponse<String> refused = call("POST", "/api/shares", "{\"path\": \"" + sneaky.replace("\\", "\\\\") + "\"}");

        assertThat(refused.statusCode()).isEqualTo(403);
    }

    @Test
    void aMissingPathIsNotFoundAndABodyWithoutOneIsABadRequest() throws Exception {
        assertThat(call("POST", "/api/shares", json(allowed.resolve("nope.txt")) + "}").statusCode()).isEqualTo(404);
        assertThat(call("POST", "/api/shares", "{}").statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/shares", "not json").statusCode()).isEqualTo(400);
    }

    @Test
    void aPublicSharesTorrentIsSavedInsideARootAndNotOverwritten() throws Exception {
        String id = (String) data(call("POST", "/api/shares", json(allowed.resolve("a.txt")) + "}")).get("id");
        java.nio.file.Path target = allowed.resolve("a.torrent");
        String body = "{\"target\": \"" + target.toString().replace("\\", "\\\\") + "\"}";

        assertThat(call("POST", "/api/shares/" + id + "/export", body).statusCode()).isEqualTo(200);
        assertThat(Files.readAllBytes(target)).startsWith((byte) 'd'); // a bencoded dictionary
        assertThat(call("POST", "/api/shares/" + id + "/export", body).statusCode()).isEqualTo(409);
        java.nio.file.Path elsewhere = outside.resolve("a.torrent");
        assertThat(call("POST", "/api/shares/" + id + "/export",
                "{\"target\": \"" + elsewhere.toString().replace("\\", "\\\\") + "\"}").statusCode()).isEqualTo(403);
        assertThat(elsewhere).doesNotExist();
    }

    @Test
    void aPrivateSharesTorrentIsNotExported() throws Exception {
        String id = (String) data(call("POST", "/api/shares", json(allowed.resolve("a.txt")) + ", \"private\": true}"))
                .get("id");
        java.nio.file.Path target = allowed.resolve("private.torrent");

        HttpResponse<String> refused = call("POST", "/api/shares/" + id + "/export",
                "{\"target\": \"" + target.toString().replace("\\", "\\\\") + "\"}");

        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(target).doesNotExist();
    }

    @Test
    void pauseResumeLimitsAndRemoveWorkAndUnknownIdsAre404() throws Exception {
        String id = (String) data(call("POST", "/api/shares", json(allowed.resolve("a.txt")) + "}")).get("id");

        assertThat(data(call("POST", "/api/shares/" + id + "/pause", null))).containsEntry("status", "PAUSED");
        assertThat(data(call("POST", "/api/shares/" + id + "/resume", null))).containsEntry("status", "SHARING");
        Map<String, Object> limited = data(call("PUT", "/api/shares/" + id + "/terms",
                "{\"expiresAt\": \"2031-02-03T04:05:06Z\", \"maxCopies\": 4}"));
        assertThat(limited).containsEntry("expiresAt", "2031-02-03T04:05:06Z").containsEntry("maxCopies", 4L);
        assertThat(call("PUT", "/api/shares/" + id + "/terms", "{\"expiresAt\": \"tomorrow\"}").statusCode())
                .isEqualTo(400);
        assertThat(call("DELETE", "/api/shares/" + id, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/api/shares/" + id, null).statusCode()).isEqualTo(404);
        assertThat(allowed.resolve("a.txt")).exists();
    }

    @Test
    void withNoRootsConfiguredTheApiShareIsOffEntirely() throws Exception {
        server.getServices().config().setSharedRoots(List.of());

        assertThat(call("POST", "/api/shares", json(allowed.resolve("a.txt")) + "}").statusCode()).isEqualTo(403);
    }
}
