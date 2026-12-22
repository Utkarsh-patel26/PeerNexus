package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.perf.Timeline;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The first tracker to answer starts the download; a tracker that hangs does not hold anything up. */
@Timeout(60)
class ParallelDiscoverySessionTest {

    private static final int PIECE = 65536;
    private static final int PIECES = 8;

    @TempDir
    Path tempDir;

    @Test
    void theDownloadFinishesWhileTheFirstListedTrackerIsStillNotAnswering() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (FakeHttpTracker hanging = new FakeHttpTracker().withInterval(1800).answeringOnlyAfter(release);
                FakeHttpTracker fast = new FakeHttpTracker().withInterval(1800)) {
            byte[] content = new byte[PIECES * PIECE];
            new Random(7).nextBytes(content);
            Path data = Files.createDirectories(tempDir.resolve("src")).resolve("payload.bin");
            Files.write(data, content);
            Path torrentPath = tempDir.resolve("payload.torrent");
            // the hanging tracker is listed first: asked one after the other, nothing would start before it answers
            new TorrentCreator.Builder().addTracker(hanging.announceUrl() + "?key=fixture-only")
                    .addTracker(fast.announceUrl())
                    .setPieceSize(PIECE).build().createTorrent(data, torrentPath, null);
            TorrentFile torrent = TorrentFile.parse(torrentPath.toFile());
            try (FakeSeeder seeder = new FakeSeeder(torrent.infoHash(), content, PIECE)) {
                fast.returningPeers(seeder.address());
                Config config = new Config();
                config.setPort(com.example.jtorrent.support.TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setLsdEnabled(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                config.setSeedAfterComplete(false);
                TorrentSession session = new TorrentSession(torrentPath.toUri(), tempDir.resolve("downloads"), config,
                        Logger.getLogger("parallel"), new ManualPeriodic());
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // the outcome is asserted through the downloaded bytes
                    }
                }, "parallel-runner");
                runner.setDaemon(true);
                Timeline timeline = Timeline.shared();
                timeline.start();
                runner.start();
                try {
                    await().atMost(Duration.ofSeconds(30)).until(session::isComplete);

                    assertThat(hanging.announces()).as("the hanging tracker was asked too, at the same time").isNotEmpty();
                    long connected = timeline.firstAt("connect-ok");
                    String hangingOrigin = java.net.URI.create(hanging.announceUrl()).resolve("/").toString();
                    String label = hangingOrigin.substring(0, hangingOrigin.length() - 1);
                    assertThat(timeline.marks()).filteredOn(mark -> mark.kind().equals("tracker-ask"))
                            .extracting(Timeline.Mark::detail).contains(label);
                    assertThat(timeline.marks()).extracting(Timeline.Mark::detail)
                            .noneMatch(detail -> detail != null && detail.contains("fixture-only"));
                    long hangingEnded = timeline.marks().stream()
                            .filter(mark -> mark.detail().equals(label)
                                    && (mark.kind().equals("tracker-reply") || mark.kind().equals("tracker-fail")))
                            .mapToLong(Timeline.Mark::millis).min().orElse(Long.MAX_VALUE);
                    assertThat(connected).as("connected to the seeder").isGreaterThanOrEqualTo(0);
                    assertThat(connected).as("the seeder was connected to before the first tracker gave up or answered")
                            .isLessThan(hangingEnded);
                } finally {
                    timeline.stop();
                    release.countDown();
                    session.stop();
                    runner.join(10_000);
                }
            }
        }
    }
}
