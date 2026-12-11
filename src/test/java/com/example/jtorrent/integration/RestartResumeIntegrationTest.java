package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Stopped half way, a download continues from what it has: the second run asks only for the missing pieces. */
class RestartResumeIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private Config config() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setSeedAfterComplete(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    @Test
    @Timeout(180)
    void theSecondRunFetchesOnlyThePiecesTheFirstRunDidNotGet() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 8, PIECE,
                    tracker.announceUrl());
            Path out = tempDir.resolve("dl");
            try (FakeSeeder partial = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .servingOnlyFirst(3)) {
                tracker.returningPeers(partial.address());
                TorrentSession first = new TorrentSession(fixture.torrentPath.toUri(), out, config(),
                        Logger.getLogger("run1"), new ManualPeriodic());
                try (RunningSession running = new RunningSession(first)) {
                    await().atMost(Duration.ofSeconds(90)).until(
                            () -> first.getCompletedPiecesSnapshot().cardinality() == 3);
                }
                assertThat(first.isComplete()).isFalse();
            }
            try (FakeSeeder full = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(full.address());
                TorrentSession second = new TorrentSession(fixture.torrentPath.toUri(), out, config(),
                        Logger.getLogger("run2"), new ManualPeriodic());
                try (RunningSession running = new RunningSession(second)) {
                    await().atMost(Duration.ofSeconds(120)).until(second::isComplete);
                }
                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
                assertThat(full.requestedPieces()).as("pieces asked of the second seeder")
                        .isNotEmpty().allMatch(piece -> piece >= 3);
                assertThat(full.bytesServed()).isEqualTo(5L * PIECE);
            }
        }
    }
}
