package com.example.jtorrent.streaming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.web.AuthManager;
import com.example.jtorrent.web.RestRouter;
import com.example.jtorrent.web.StreamEndpoint;
import com.example.jtorrent.web.WebServer;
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
import org.mockito.Mockito;

/**
 * A loopback seeder, a real downloading session, and an authenticated HTTP Range request for a file that is still
 * downloading: the bytes are right and the pieces they need were requested first.
 */
class StreamingEndToEndTest {

    private static final int PIECE = 16384;
    private static final long[] FILES = {400_000, 600_000, 100_000};
    private static final String PASSWORD = "secret";

    @TempDir
    Path tempDir;

    @Test
    @Timeout(120)
    void aRangeRequestForAFileThatIsStillDownloadingReturnsTheRightBytesAndPrioritisesItsPieces() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                    FILES, PIECE, tracker.announceUrl());
            int totalPieces = fixture.torrent.pieces().size();
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).gated()) {
                tracker.returningPeers(seeder.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                config.setWebPort(0);
                config.setWebSocketPort(0);
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("downloads"),
                        config, Logger.getLogger("e2e"), new ManualPeriodic());
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // asserted through the stream
                    }
                }, "session-runner");
                runner.setDaemon(true);
                runner.start();

                StreamingManager streaming = new StreamingManager(0);
                WebServer web = new WebServer(config, Mockito.mock(RestRouter.class), new AuthManager(PASSWORD));
                web.setStreamEndpoint(new StreamEndpoint(streaming, h -> session));
                web.start();
                try {
                    await().atMost(Duration.ofSeconds(30)).until(() -> !seeder.requestedPieces().isEmpty());
                    // the gated seeder never answers, so the pipeline fills up and then stops growing
                    java.util.concurrent.atomic.AtomicInteger last = new java.util.concurrent.atomic.AtomicInteger(-1);
                    await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(20)).until(() -> {
                        int now = seeder.requestedPieces().size();
                        return now == last.getAndSet(now) && now >= 2;
                    });
                    int pipelined = seeder.requestedPieces().size();

                    // file 1 starts at torrent byte 400000. Pieces are chosen at random, so look for a place in the
                    // file, late in the torrent, whose piece is not among the ones already requested.
                    long offset = 500_000;
                    while ((int) ((400_000 + offset) / PIECE) <= pipelined + 2
                            || seeder.requestedPieces().contains((int) ((400_000 + offset) / PIECE))) {
                        offset -= PIECE;
                    }
                    int neededPiece = (int) ((400_000 + offset) / PIECE);
                    assertThat(neededPiece).as("a piece late in the torrent").isGreaterThan(pipelined + 2);
                    assertThat(seeder.requestedPieces()).doesNotContain(neededPiece);

                    String auth = "Basic " + Base64.getEncoder().encodeToString(("admin:" + PASSWORD).getBytes());
                    HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + web.getPort()
                            + "/api/torrents/" + fixture.torrent.infoHashHex() + "/files/1/stream"))
                            .header("Authorization", auth)
                            .header("Range", "bytes=" + offset + "-" + (offset + 99)).build();
                    var future = HttpClient.newHttpClient().sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());

                    await().atMost(Duration.ofSeconds(30)).until(() -> session.getPriorityPieces().get(neededPiece));
                    seeder.release();
                    HttpResponse<byte[]> response = future.get();

                    assertThat(response.statusCode()).isEqualTo(206);
                    assertThat(response.headers().firstValue("Content-Range"))
                            .hasValue("bytes " + offset + "-" + (offset + 99) + "/600000");
                    assertThat(response.body()).isEqualTo(Arrays.copyOfRange(fixture.content,
                            (int) (400_000 + offset), (int) (400_000 + offset + 100)));

                    List<Integer> requested = seeder.requestedPieces();
                    assertThat(requested).contains(neededPiece);
                    assertThat(requested.indexOf(neededPiece)).as("requested ahead of the normal order")
                            .isLessThan(pipelined + 10).isLessThan(totalPieces - 5);

                    HttpResponse<Void> noAuth = HttpClient.newHttpClient().send(
                            HttpRequest.newBuilder(request.uri()).build(), HttpResponse.BodyHandlers.discarding());
                    assertThat(noAuth.statusCode()).as("authentication is required").isEqualTo(401);
                } finally {
                    web.stop();
                    streaming.stop();
                    session.stop();
                    runner.join(15_000);
                }
            }
        }
    }
}
