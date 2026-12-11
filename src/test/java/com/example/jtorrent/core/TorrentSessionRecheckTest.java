package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.persistence.DownloadState;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A forced recheck finds the pieces whose bytes on disk no longer match, and the saved state agrees. */
class TorrentSessionRecheckTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(120)
    void recheckCountsOnlyTheIntactPiecesAndForgetsTheDamagedOneInTheSavedState() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(false);
                Path stateDir = Files.createDirectories(tempDir.resolve("state"));
                config.setStateDirectory(stateDir.toString());
                Path downloads = tempDir.resolve("dl");
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), downloads, config,
                        Logger.getLogger("recheck"), new ManualPeriodic());
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // finished
                    }
                }, "recheck-runner");
                runner.setDaemon(true);
                runner.start();
                await().atMost(Duration.ofSeconds(60)).until(() -> tracker.events().contains("completed"));
                await().atMost(Duration.ofSeconds(30)).until(() -> !session.isRunning());
                runner.join(15_000);

                Path file = downloads.resolve(fixture.torrent.name());
                if (!Files.isRegularFile(file)) {
                    try (var walk = Files.walk(downloads)) {
                        file = walk.filter(Files::isRegularFile).findFirst().orElseThrow();
                    }
                }
                try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
                    raf.seek(2L * PIECE + 10);
                    int b = raf.read();
                    raf.seek(2L * PIECE + 10);
                    raf.write(b ^ 0xFF);
                }

                int valid = session.forceRecheck();

                assertThat(valid).isEqualTo(3);
                DownloadState saved;
                try (var files = Files.list(stateDir)) {
                    saved = DownloadState.load(
                            files.filter(p -> p.toString().endsWith(".state")).findFirst().orElseThrow());
                }
                assertThat(saved.isPieceComplete(2)).as("the damaged piece is no longer recorded complete").isFalse();
                assertThat(saved.getCompletedPieceCount()).isEqualTo(3);
                assertThat(saved.getDownloadedBytes()).isEqualTo(3L * PIECE);
            }
        }
    }

    @Test
    @Timeout(60)
    void recheckOfASessionThatWasNeverStartedReportsFailure() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker()) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, PIECE,
                    tracker.announceUrl());
            Config config = new Config();
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                    Logger.getLogger("recheck"), new ManualPeriodic());

            assertThat(session.forceRecheck()).isEqualTo(-1);
        }
    }
}
