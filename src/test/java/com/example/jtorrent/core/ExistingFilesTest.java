package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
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

/** A torrent started over files that are already on disk, with no saved state, adopts the pieces that verify. */
class ExistingFilesTest {

    private static final int PIECE = 16384;
    private static final int PIECES = 4;

    @TempDir
    Path tempDir;

    private Config config() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setSeedAfterComplete(true);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    private Thread run(TorrentSession session) {
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // outcome asserted through the session
            }
        }, "session-runner");
        runner.setDaemon(true);
        runner.start();
        return runner;
    }

    @Test
    @Timeout(120)
    void completeFilesAreRecognisedAtStartAndServedToALeecherWithoutDownloadingAnything() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            Path out = Files.createDirectories(tempDir.resolve("share"));
            Files.write(out.resolve("payload.bin"), fixture.content);
            Config config = config();
            ManualPeriodic chokeTimer = new ManualPeriodic();
            TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config,
                    Logger.getLogger("existing"), chokeTimer);
            Thread runner = run(session);

            try {
                await().atMost(Duration.ofSeconds(30))
                    .until(() -> session.isComplete() && !tracker.announces().isEmpty());
                assertThat(tracker.announces().getFirst().left()).as("announced as a seed").isZero();

                try (FakeLeecher leecher = new FakeLeecher(fixture.torrent.infoHash(), config.getPort())) {
                    leecher.sendInterested();
                    await().atMost(Duration.ofSeconds(30)).until(() -> {
                        chokeTimer.fire();
                        return leecher.isUnchoked();
                    });
                    for (int piece = 0; piece < PIECES; piece++) {
                        leecher.request(piece, 0, PIECE);
                    }
                    await().atMost(Duration.ofSeconds(30)).until(() -> leecher.bytesReceived() == (long) PIECES * PIECE);
                }
            } finally {
                session.stop();
                runner.join(30_000);
            }
            assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
        }
    }

    @Test
    @Timeout(120)
    void aDamagedPieceIsDownloadedAgainAndTheGoodPiecesAreKept() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            byte[] damaged = fixture.content.clone();
            damaged[2 * PIECE + 5] ^= 0x55;
            Path out = Files.createDirectories(tempDir.resolve("share"));
            Files.write(out.resolve("payload.bin"), damaged);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), out, config(),
                        Logger.getLogger("damaged"), new ManualPeriodic());
                Thread runner = run(session);

                try {
                    await().atMost(Duration.ofSeconds(60)).until(session::isComplete);
                } finally {
                    session.stop();
                    runner.join(30_000);
                }

                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
                assertThat(seeder.requestedBlocks()).as("only the damaged piece was requested")
                        .allMatch(block -> block.startsWith("2:")).isNotEmpty();
            }
        }
    }
}
