package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.persistence.DownloadState;
import com.example.jtorrent.storage.FilePriority;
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

/**
 * Files a=[0,40000) b=[40000,140000) c=[140000,170000) with 16384-byte pieces: pieces 3 to 7 hold only b.
 */
class SessionFilePriorityTest {

    private static final int PIECE = 16384;
    private static final long[] LENGTHS = {40_000, 100_000, 30_000};

    @TempDir
    Path tempDir;

    private Config config() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    private TorrentSession session(TorrentFixture fixture, Config config) {
        return new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                Logger.getLogger("priority"), new ManualPeriodic());
    }

    private Thread run(TorrentSession session) {
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // stopped by the test
            }
        }, "priority-runner");
        runner.setDaemon(true);
        runner.start();
        return runner;
    }

    @Test
    @Timeout(120)
    void piecesHeldOnlyByASkippedFileAreNeverRequestedAndTheDownloadStillCompletes() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                    LENGTHS, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = session(fixture, config());
                session.setFilePriority(1, FilePriority.SKIP);
                Thread runner = run(session);

                await().atMost(Duration.ofSeconds(90)).until(session::isComplete);
                session.stop();
                runner.join(15_000);

                assertThat(seeder.requestedPieces()).isNotEmpty().doesNotContain(3, 4, 5, 6, 7)
                        .contains(0, 1, 2, 8, 9, 10);
                assertThat(session.getFilePriority(1)).isEqualTo(FilePriority.SKIP);
                assertThat(session.getFilePriority(0)).isEqualTo(FilePriority.NORMAL);
            }
        }
    }

    @Test
    @Timeout(120)
    void aPriorityChangedWhileRunningIsSavedAndKeptAfterARestart() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                    LENGTHS, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).gated()) {
                tracker.returningPeers(seeder.address());
                Config config = config();
                TorrentSession session = session(fixture, config);
                Thread runner = run(session);
                await().atMost(Duration.ofSeconds(60)).until(() -> !seeder.requestedPieces().isEmpty());

                session.setFilePriority(2, FilePriority.HIGH);
                session.setFilePriority(0, FilePriority.SKIP);
                session.stop();
                runner.join(15_000);

                Path stateFile = Path.of(config.getStateDirectory(), fixture.torrent.infoHashHex() + ".state");
                DownloadState saved = DownloadState.load(stateFile);
                assertThat(saved.getFilePriority(0)).isEqualTo(0);
                assertThat(saved.getFilePriority(1)).isEqualTo(2);
                assertThat(saved.getFilePriority(2)).isEqualTo(3);

                TorrentSession again = session(fixture, config);
                Thread second = run(again);
                await().atMost(Duration.ofSeconds(60)).until(again::isRunning);
                assertThat(again.getFilePriority(0)).isEqualTo(FilePriority.SKIP);
                assertThat(again.getFilePriority(2)).isEqualTo(FilePriority.HIGH);
                again.stop();
                second.join(15_000);
            }
        }
    }

    @Test
    void aFileThatDoesNotExistCannotBeGivenAPriority() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                    LENGTHS, PIECE, tracker.announceUrl());
            TorrentSession session = session(fixture, config());
            assertThatThrownBy(() -> session.setFilePriority(-1, FilePriority.HIGH))
                    .isInstanceOf(IllegalArgumentException.class);
            Thread runner = run(session);
            await().atMost(Duration.ofSeconds(30)).until(() -> session.getTorrentFile() != null);

            assertThatThrownBy(() -> session.setFilePriority(3, FilePriority.HIGH))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("The torrent has no file 3");
            session.stop();
            runner.join(15_000);
        }
    }
}
