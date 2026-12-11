package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeLeecher;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The shared PerformanceMetrics are fed by the network, scheduler, disk and tracker code of a real transfer. */
class MetricsFeedTest {

    private static final int PIECE = 16384;
    private static final int PIECES = 4;

    @TempDir
    Path tempDir;

    private final PerformanceMetrics metrics = PerformanceMetrics.shared();

    private Config config() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setSeedAfterComplete(true);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    private long histogramCount(String name) {
        PerformanceMetrics.Histogram h = metrics.getHistogram(name);
        return h == null ? 0 : h.getCount();
    }

    @Test
    @Timeout(120)
    void aDownloadWithACorruptPeerCountsBytesPiecesFailuresDiskWritesPeersAndTrackerAnnounces() throws Exception {
        long bytesBefore = metrics.getCounter(PerformanceMetrics.BYTES_DOWNLOADED);
        long verifiedBefore = metrics.getCounter(PerformanceMetrics.PIECES_VERIFIED);
        long failedBefore = metrics.getCounter(PerformanceMetrics.PIECES_FAILED);
        long writesBefore = metrics.getCounter(PerformanceMetrics.DISK_WRITES);
        long peersBefore = metrics.getCounter(PerformanceMetrics.PEERS_CONNECTED);
        long announcesBefore = metrics.getCounter(PerformanceMetrics.TRACKER_ANNOUNCES);
        long timingsBefore = histogramCount(PerformanceMetrics.TRACKER_RESPONSE_TIME_MS);

        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            try (FakeSeeder bad = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE, "127.0.0.5")
                    .corrupting();
                    FakeSeeder good = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).gated()) {
                tracker.returningPeers(bad.address(), good.address());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"),
                        config(), Logger.getLogger("metrics-feed"), new ManualPeriodic());
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // outcome asserted below
                    }
                }, "session-runner");
                runner.setDaemon(true);
                runner.start();

                await().atMost(Duration.ofSeconds(60)).until(
                        () -> metrics.getCounter(PerformanceMetrics.PIECES_FAILED) > failedBefore);
                good.release();
                await().atMost(Duration.ofSeconds(90)).until(session::isComplete);

                assertThat(metrics.getCounter(PerformanceMetrics.PIECES_VERIFIED) - verifiedBefore).isEqualTo(PIECES);
                assertThat(metrics.getCounter(PerformanceMetrics.BYTES_DOWNLOADED) - bytesBefore)
                        .isGreaterThanOrEqualTo(fixture.content.length);
                assertThat(metrics.getCounter(PerformanceMetrics.DISK_WRITES) - writesBefore)
                        .isGreaterThanOrEqualTo(PIECES);
                assertThat(metrics.getCounter(PerformanceMetrics.PEERS_CONNECTED) - peersBefore).isGreaterThanOrEqualTo(2);
                assertThat(metrics.getCounter(PerformanceMetrics.TRACKER_ANNOUNCES) - announcesBefore)
                        .isGreaterThanOrEqualTo(1);
                assertThat(histogramCount(PerformanceMetrics.TRACKER_RESPONSE_TIME_MS) - timingsBefore)
                        .isGreaterThanOrEqualTo(1);
                session.stop();
                runner.join(30_000);
            }
        }
    }

    @Test
    @Timeout(120)
    void seedingToALeecherCountsUploadedBytesDiskReadsAndPeerDisconnects() throws Exception {
        long upBefore = metrics.getCounter(PerformanceMetrics.BYTES_UPLOADED);
        long readsBefore = metrics.getCounter(PerformanceMetrics.DISK_READS);
        long goneBefore = metrics.getCounter(PerformanceMetrics.PEERS_DISCONNECTED);

        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            try (FakeSeeder origin = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(origin.address());
                Config config = config();
                ManualPeriodic chokeTimer = new ManualPeriodic();
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                        Logger.getLogger("metrics-seed"), chokeTimer);
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // outcome asserted below
                    }
                }, "seed-runner");
                runner.setDaemon(true);
                runner.start();
                await().atMost(Duration.ofSeconds(60)).until(() -> tracker.events().contains("completed"));

                try (FakeLeecher leecher = new FakeLeecher(fixture.torrent.infoHash(), config.getPort())) {
                    leecher.sendInterested();
                    await().atMost(Duration.ofSeconds(30)).until(() -> {
                        chokeTimer.fire();
                        return leecher.isUnchoked();
                    });
                    leecher.request(0, 0, PIECE);
                    await().atMost(Duration.ofSeconds(30)).until(
                            () -> metrics.getCounter(PerformanceMetrics.BYTES_UPLOADED) - upBefore >= PIECE);
                }

                assertThat(metrics.getCounter(PerformanceMetrics.DISK_READS) - readsBefore).isGreaterThanOrEqualTo(1);
                await().atMost(Duration.ofSeconds(30)).until(
                        () -> metrics.getCounter(PerformanceMetrics.PEERS_DISCONNECTED) > goneBefore);
                session.stop();
                runner.join(30_000);
            }
        }
    }
}
