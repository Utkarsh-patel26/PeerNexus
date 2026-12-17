package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.util.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The headless server: settings are applied at start, and the speed limits can be read and changed over REST. */
@Timeout(120)
class HeadlessServerSettingsTest {

    @TempDir
    Path tempDir;

    private HeadlessServer server;
    private ConfigStore store;
    private Logger.LogLevel levelBefore;
    private Path fileBefore;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        levelBefore = Logger.getGlobalLevel();
        fileBefore = Logger.getLogFile();
        Config config = new Config();
        config.setWebPort(0);
        config.setWebSocketPort(0);
        config.setStreamPort(0);
        config.setWebPassword("secret");
        config.setLogLevel("WARN");
        config.setStateDirectory(tempDir.resolve("state").toString());
        config.setMaxUploadBytesPerSec(10 * 1024);
        store = new ConfigStore(tempDir.resolve("config.json"));
        server = new HeadlessServer(config, store, null, "127.0.0.1");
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
                && server.getWebServer().getPort() > 0 && server.getStreamingManager().getPort() > 0);
    }

    @AfterEach
    void stop() {
        server.stop();
        Logger.setGlobalLevel(levelBefore);
        Logger.setLogFile(fileBefore);
    }

    private HttpResponse<String> call(String method, String body, boolean authenticated) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + "/api/settings/limits"));
        if (authenticated) {
            request.header("Authorization", "Basic " + Base64.getEncoder().encodeToString("admin:secret".getBytes()));
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(HttpResponse<String> response) {
        Map<String, Object> envelope = (Map<String, Object>) Json.parse(response.body());
        return (Map<String, Object>) envelope.get("data");
    }

    @Test
    void theLogLevelOfTheConfigIsAppliedWhenTheServerStarts() {
        assertThat(Logger.getGlobalLevel()).isEqualTo(Logger.LogLevel.WARN);
    }

    @Test
    void theStreamServerListensOnItsOwnPort() {
        assertThat(server.getStreamingManager().getPort()).isPositive();
    }

    @Test
    void getReturnsTheCurrentSpeedLimitsInKilobytes() throws Exception {
        HttpResponse<String> response = call("GET", null, true);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(data(response)).containsEntry("maxUploadKBps", 10L).containsEntry("maxDownloadKBps", 0L);
    }

    @Test
    void putChangesTheLiveLimiterAndSavesTheSettings() throws Exception {
        HttpResponse<String> response = call("PUT", "{\"maxUploadKBps\": 50, \"maxDownloadKBps\": 400}", true);

        assertThat(data(response)).containsEntry("maxUploadKBps", 50L).containsEntry("maxDownloadKBps", 400L);
        assertThat(server.getSessionManager().getBandwidthLimiter().getGlobalUploadLimit()).isEqualTo(50 * 1024);
        assertThat(server.getSessionManager().getBandwidthLimiter().getGlobalDownloadLimit()).isEqualTo(400 * 1024);
        Config saved = store.load();
        assertThat(saved.getMaxUploadBytesPerSec()).isEqualTo(50 * 1024);
        assertThat(saved.getMaxDownloadBytesPerSec()).isEqualTo(400 * 1024);
        assertThat(data(call("GET", null, true))).containsEntry("maxUploadKBps", 50L);
    }

    @Test
    void putWithOneKeyLeavesTheOtherLimitAlone() throws Exception {
        call("PUT", "{\"maxDownloadKBps\": 99}", true);

        assertThat(server.getSessionManager().getBandwidthLimiter().getGlobalUploadLimit()).isEqualTo(10 * 1024);
        assertThat(server.getSessionManager().getBandwidthLimiter().getGlobalDownloadLimit()).isEqualTo(99 * 1024);
    }

    @SuppressWarnings("unchecked")
    private static String error(HttpResponse<String> response) {
        Map<String, Object> envelope = (Map<String, Object>) Json.parse(response.body());
        assertThat(envelope).containsEntry("success", false);
        return (String) envelope.get("error");
    }

    @Test
    void badRequestsAreRejectedWithTheReasonAndChangeNothing() throws Exception {
        assertThat(error(call("PUT", "{\"maxUploadKBps\": -5}", true)))
                .isEqualTo("\"maxUploadKBps\" must be a whole number of at least 0");
        assertThat(error(call("PUT", "{\"maxDownloadKBps\": \"fast\"}", true)))
                .isEqualTo("\"maxDownloadKBps\" must be a whole number of at least 0");
        assertThat(error(call("PUT", "{\"speed\": 1}", true))).isEqualTo("Unknown setting \"speed\"");
        assertThat(error(call("PUT", "{}", true)))
                .isEqualTo("No settings given; send maxUploadKBps and/or maxDownloadKBps");
        assertThat(error(call("PUT", "{\"maxUploadKBps\": ", true)))
                .isEqualTo("Invalid JSON at line 1, column 19 (at $.maxUploadKBps): expected a value but found end of input");
        assertThat(server.getSessionManager().getBandwidthLimiter().getGlobalUploadLimit()).isEqualTo(10 * 1024);
    }

    @Test
    void theEndpointRequiresAuthentication() throws Exception {
        assertThat(call("GET", null, false).statusCode()).isEqualTo(401);
        assertThat(call("PUT", "{\"maxUploadKBps\": 1}", false).statusCode()).isEqualTo(401);
        assertThat(server.getSessionManager().getBandwidthLimiter().getGlobalUploadLimit()).isEqualTo(10 * 1024);
    }
}
