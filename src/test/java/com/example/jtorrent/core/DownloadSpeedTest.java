package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A connection must not be slower than the work it does: no pause after every received block. */
class DownloadSpeedTest {

    private static final int PIECE = 262_144;
    private static final int PIECES = 96; // 24 MiB: 1536 blocks of 16 KiB

    @TempDir
    Path tempDir;

    @Test
    @Timeout(120)
    void oneConnectionOverLoopbackCarriesMoreThanTheFiveMillisecondPerBlockCeilingAllowed() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Path source = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.create(source, PIECES, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setLsdEnabled(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                config.setSeedAfterComplete(false);
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("downloads"),
                        config, Logger.getLogger("speed"), new ManualPeriodic());
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // the outcome is asserted through the downloaded bytes
                    }
                }, "speed-runner");
                runner.setDaemon(true);
                runner.start();

                double mibPerSecond;
                try {
                    await().atMost(Duration.ofSeconds(30)).until(() -> session.getTotalDownloadedBytes() > 0);
                    long started = System.nanoTime();
                    long startBytes = session.getTotalDownloadedBytes();
                    await().atMost(Duration.ofSeconds(90)).until(session::isComplete);
                    double seconds = (System.nanoTime() - started) / 1e9;
                    mibPerSecond = (session.getTotalDownloadedBytes() - startBytes) / 1048576.0 / seconds;
                } finally {
                    session.stop();
                    runner.join(15_000);
                }

                // a pause of 5 ms after every 16 KiB block allows at most 3.1 MiB/s (a slow shared CI runner measured 4.1 without it)
                assertThat(mibPerSecond).as("MiB/s over one loopback connection").isGreaterThan(3.5);
            }
        }
    }
}
