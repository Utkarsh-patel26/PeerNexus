package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.scheduler.BandwidthLimiter;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeLeecher;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A 200 KB/s upload limit, measured on an injected clock: the waiting advances the clock, so no real time passes. */
class UploadLimitIntegrationTest {

    private static final int PIECE = 16384;
    private static final int PIECES = 64;
    private static final long LIMIT = 200 * 1024;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void aMegabyteLeavesNoFasterThanTwoHundredKilobytesPerSecondOfClockTime() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            Path out = Files.createDirectories(tempDir.resolve("share"));
            Files.write(out.resolve("payload.bin"), fixture.content);
            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setSeedAfterComplete(true);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            AtomicLong clock = new AtomicLong(1_000_000);
            BandwidthLimiter limiter = new BandwidthLimiter(LIMIT, 0, clock::get, millis -> clock.addAndGet(millis));
            TorrentSessionManager manager = new TorrentSessionManager(config, limiter);
            try {
                String hash = manager.addTorrent(fixture.torrentPath.toString(), out.toString());
                manager.startTorrent(hash);
                TorrentSession seeder = manager.getSession(hash);
                await().atMost(Duration.ofSeconds(30)).until(seeder::isComplete);
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);
                try (FakeLeecher leecher = new FakeLeecher(fixture.torrent.infoHash(), manager.getListenPort())) {
                    leecher.sendInterested();
                    await().atMost(Duration.ofSeconds(60)).until(leecher::isUnchoked);
                    long start = clock.get();
                    for (int piece = 0; piece < PIECES; piece++) {
                        leecher.request(piece, 0, PIECE);
                    }
                    await().atMost(Duration.ofSeconds(120))
                            .until(() -> leecher.bytesReceived() == (long) PIECES * PIECE);
                    long elapsedMillis = clock.get() - start;

                    long total = (long) PIECES * PIECE;
                    long atLeast = (total - LIMIT) * 1000 / LIMIT; // at most one second's worth may go out as a burst
                    assertThat(elapsedMillis).as("clock time for %d bytes", total).isGreaterThanOrEqualTo(atLeast);
                    assertThat(elapsedMillis).as("and not much more than the limit needs")
                            .isLessThanOrEqualTo(total * 1000 / LIMIT + 1000);
                }
            } finally {
                manager.shutdown();
            }
        }
    }
}
