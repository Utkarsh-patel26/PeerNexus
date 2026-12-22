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
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
                assertThat(session.isComplete()).isFalse();
                assertThat(session.isCompleted()).isFalse();
                DownloadState saved;
                try (var files = Files.list(stateDir)) {
                    saved = DownloadState.load(
                            files.filter(p -> p.toString().endsWith(".state")).findFirst().orElseThrow());
                }
                assertThat(saved.isPieceComplete(2)).as("the damaged piece is no longer recorded complete").isFalse();
                assertThat(saved.getStatus()).isEqualTo(DownloadState.DownloadStatus.PAUSED);
                assertThat(saved.getCompletedPieceCount()).isEqualTo(3);
                assertThat(saved.getDownloadedBytes()).isEqualTo(3L * PIECE);
            }
        }
    }

    @Test
    @Timeout(60)
    void resumeOnlyDownloadsTheDamagedPieceAndRebuildsByteAccounting() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Path dir = Files.createDirectories(tempDir.resolve("dl"));
                Path payload = dir.resolve("payload.bin");
                byte[] damaged = fixture.content.clone();
                damaged[2 * PIECE] ^= 1;
                Files.write(payload, damaged);
                Path state = Files.createDirectories(tempDir.resolve("state"));
                DownloadState saved = new DownloadState(fixture.torrent.infoHash(), fixture.torrent.name(),
                        fixture.content.length, 4);
                for (int i = 0; i < 4; i++) {
                    saved.markPieceComplete(i);
                }
                saved.setDownloadedBytes(5L * PIECE);
                saved.setStatus(DownloadState.DownloadStatus.COMPLETED);
                Path checkpoint = state.resolve(saved.getStateFileName());
                saved.save(checkpoint);
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(false);
                config.setStateDirectory(state.toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), dir, config,
                        Logger.getLogger("resume"), new ManualPeriodic());
                session.start();

                assertThat(seeder.requestedPieces()).containsExactly(2);
                assertThat(Files.readAllBytes(payload)).isEqualTo(fixture.content);
                DownloadState result = DownloadState.load(checkpoint);
                assertThat(result.isComplete()).isTrue();
                assertThat(result.getDownloadedBytes()).isEqualTo(fixture.content.length);
            }
        }
    }

    @Test
    @Timeout(60)
    void resumeClearsAClaimedPieceWhenItsSkippedFileIsTruncated() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker(); var runner = Executors.newSingleThreadExecutor()) {
            Path origin = Files.createDirectory(tempDir.resolve("src"));
            Path folder = Files.createDirectory(origin.resolve("album"));
            byte[] kept = new byte[PIECE];
            kept[0] = 1;
            Files.write(folder.resolve("a.bin"), kept);
            Files.write(folder.resolve("b.bin"), new byte[PIECE]);
            TorrentFixture fixture = TorrentFixture.fromFolder(origin, folder, PIECE, tracker.announceUrl());
            Path downloads = Files.createDirectory(tempDir.resolve("dl"));
            Path destination = Files.createDirectory(downloads.resolve("album"));
            Files.write(destination.resolve("a.bin"), kept);
            Path truncated = Files.write(destination.resolve("b.bin"), new byte[1]);
            Path state = Files.createDirectory(tempDir.resolve("state"));
            DownloadState saved = new DownloadState(fixture.torrent.infoHash(), fixture.torrent.name(), 2L * PIECE, 2);
            saved.setLayout("rooted");
            saved.setFilePriorities(new int[] {2, 0});
            saved.markPieceComplete(0);
            saved.markPieceComplete(1);
            saved.setDownloadedBytes(2L * PIECE);
            saved.setStatus(DownloadState.DownloadStatus.COMPLETED);
            Path checkpoint = state.resolve(saved.getStateFileName());
            saved.save(checkpoint);

            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setStateDirectory(state.toString());
            TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), downloads, config,
                    Logger.getLogger("resume"), new ManualPeriodic());
            var run = runner.submit(() -> {
                session.start();
                return null;
            });
            try {
                await().atMost(Duration.ofSeconds(20)).until(() -> tracker.events().contains("started"));
                assertThat(session.getCompletedPiecesSnapshot().stream().toArray()).containsExactly(0);
                assertThat(session.getStorageError()).isNull();
            } finally {
                session.stop();
            }
            run.get(15, TimeUnit.SECONDS);
            assertThat(Files.size(truncated)).isEqualTo(1);
            assertThat(DownloadState.load(checkpoint).getDownloadedBytes()).isEqualTo(PIECE);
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
