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
                // the first sample is the start: a fast run is over before anyone looks at it a first time
                java.util.List<long[]> samples = new java.util.ArrayList<>(); // {nanoTime, bytes}
                samples.add(new long[] {System.nanoTime(), 0});
                runner.start();

                double mibPerSecond;
                try {
                    await().atMost(Duration.ofSeconds(30)).until(() -> session.getTotalDownloadedBytes() > 0);
                    // the rate of the best second, not the average of the run: a pause after every block caps every
                    // second of the run at its ceiling, while a runner that is busy with something else only drags
                    // some seconds down
                    samples.add(new long[] {System.nanoTime(), session.getTotalDownloadedBytes()});
                    await().pollInterval(Duration.ofMillis(250)).atMost(Duration.ofSeconds(90)).until(() -> {
                        samples.add(new long[] {System.nanoTime(), session.getTotalDownloadedBytes()});
                        return session.isComplete();
                    });
                    double best = 0;
                    for (int i = 0; i < samples.size(); i++) {
                        for (int j = i + 1; j < samples.size(); j++) {
                            double seconds = (samples.get(j)[0] - samples.get(i)[0]) / 1e9;
                            if (seconds >= 1.0) {
                                best = Math.max(best, (samples.get(j)[1] - samples.get(i)[1]) / 1048576.0 / seconds);
                                break;
                            }
                        }
                    }
                    if (best == 0 && samples.size() >= 2) { // all done within one second: the whole run is the window
                        long[] first = samples.get(0);
                        long[] last = samples.get(samples.size() - 1);
                        best = (last[1] - first[1]) / 1048576.0 / Math.max(1e-3, (last[0] - first[0]) / 1e9);
                    }
                    mibPerSecond = best;
                } finally {
                    session.stop();
                    runner.join(15_000);
                }

                // a pause of 5 ms after every 16 KiB block allows at most 3.1 MiB/s in any second
                assertThat(mibPerSecond).as("MiB/s in the best second of one loopback connection").isGreaterThan(3.5);
            }
        }
    }
}
