package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.share.ShareReceiver;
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
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A file received from a share link can be played while it is still arriving. */
class ShareStreamingIntegrationTest {

    private static final int PIECE = 16384;
    private static final int PIECES = 12;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void aRangeRequestOnALinkSessionReturnsTheSourceBytesWhileTheRestIsStillMissing() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).noise(com.example.jtorrent.support.TestIdentity.sender(tempDir))
                    .withMetadata(fixture.torrent.infoBytes()).servingOnlyFirst(6)) {
                String link = ShareLink.of(fixture.torrent.infoHash(), com.example.jtorrent.support.TestIdentity.sender(tempDir).nodeId(), List.<URI>of(),
                        List.of("127.0.0.1:" + seeder.address().getPort()), "payload.bin", fixture.content.length,
                        null).toPeerNexusUri();
                Config config = new Config();
                config.setWebPort(0);
                config.setWebSocketPort(0);
                config.setStreamPort(0);
                config.setWebPassword("secret");
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(true);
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
                    String hash = new ShareReceiver(server.getSessionManager()).receive(link,
                            tempDir.resolve("out"));
                    await().atMost(Duration.ofSeconds(60)).until(() -> {
                        TorrentSession session = server.getSessionManager().getSession(hash);
                        return session != null && session.isRunning() && session.getTorrentFile() != null;
                    });

                    int from = 2 * PIECE + 100;
                    int to = 4 * PIECE + 4999;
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
                    assertThat(server.getSessionManager().getSession(hash).isComplete())
                            .as("the sender only has the first six pieces, so the download is still going on")
                            .isFalse();
                } finally {
                    var sessions = new java.util.ArrayList<>(server.getSessionManager().getAllSessions());
                    server.stop();
                    await().atMost(Duration.ofSeconds(30)).until(() -> sessions.stream().noneMatch(
                            TorrentSession::isRunning));
                }
            }
        }
    }
}
