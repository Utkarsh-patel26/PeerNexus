package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.web.HeadlessServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A player's Range request to the running server returns exactly the requested bytes of the downloading file. */
class StreamingRangeIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void aRangeRequestIsAnsweredWith206AndTheRequestedBytes() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 6, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Config config = new Config();
                config.setWebPort(0);
                config.setWebSocketPort(0);
                config.setStreamPort(0);
                config.setWebPassword("secret");
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(true); // a finished session that ends would answer 409, and this tiny download finishes at once
                config.setStateDirectory(tempDir.resolve("state").toString());
                config.setDownloadDirectory(tempDir.resolve("downloads").toString());
                HeadlessServer server = new HeadlessServer(config, new ConfigStore(tempDir.resolve("config.json")), null, "127.0.0.1");
                Thread runner = new Thread(() -> {
                    try {
                        server.start();
                    } catch (Exception ignored) {
                        // stopped below
                    }
                }, "headless");
                runner.setDaemon(true);
                runner.start();
                try {
                    await().atMost(Duration.ofSeconds(30)).until(() -> server.getWebServer().isRunning()
                            && server.getWebServer().getPort() > 0);
                    String hash = server.getSessionManager().addTorrent(fixture.torrentPath.toString(),
                            tempDir.resolve("out").toString());
                    server.getSessionManager().startTorrent(hash);
                    // The endpoint answers 409 until the session is running with its metadata: wait for that, not for time
                    await().atMost(Duration.ofSeconds(30)).until(() -> {
                        var session = server.getSessionManager().getSession(hash);
                        return session != null && session.isRunning() && session.getTorrentFile() != null;
                    });

                    int from = PIECE + 100;
                    int to = 3 * PIECE + 4999;
                    HttpResponse<byte[]> response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + "/api/torrents/" + hash
                                    + "/files/0/stream"))
                            .header("Authorization", "Basic "
                                    + Base64.getEncoder().encodeToString("admin:secret".getBytes()))
                            .header("Range", "bytes=" + from + "-" + to).build(),
                            HttpResponse.BodyHandlers.ofByteArray());

                    assertThat(response.statusCode()).isEqualTo(206);
                    assertThat(response.headers().firstValue("Content-Range")).contains(
                            "bytes " + from + "-" + to + "/" + fixture.content.length);
                    assertThat(response.body()).isEqualTo(Arrays.copyOfRange(fixture.content, from, to + 1));
                } finally {
                    var sessions = new java.util.ArrayList<>(server.getSessionManager().getAllSessions());
                    server.stop();
                    await().atMost(Duration.ofSeconds(30)).until(() -> sessions.stream().noneMatch(
                            com.example.jtorrent.core.TorrentSession::isRunning));
                }
            }
        }
    }
}
