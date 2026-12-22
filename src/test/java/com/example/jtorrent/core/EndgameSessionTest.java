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
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Endgame against fake peers: duplicate requests go to the other peer, CANCEL goes to the losers, nothing is written twice. */
class EndgameSessionTest {

    private static final int PIECE = 32768; // two blocks per piece
    private static final int PIECES = 2;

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

    private Thread run(TorrentSession session) {
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // asserted through the outcome
            }
        }, "session-runner");
        runner.setDaemon(true);
        runner.start();
        return runner;
    }

    @Test
    @Timeout(120)
    void everyBlockIsRequestedFromBothPeersAndTheLoserIsToldToCancelWhenTheWinnerDelivers() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            try (FakeSeeder first = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).gated();
                    FakeSeeder second = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE, "127.0.0.6")
                            .gated()) {
                tracker.returningPeers(first.address(), second.address());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config(),
                        Logger.getLogger("endgame-session"), new ManualPeriodic());
                Thread runner = run(session);

                List<String> allBlocks = List.of("0:0", "0:16384", "1:0", "1:16384");
                await().atMost(Duration.ofSeconds(60)).until(() -> first.requestedBlocks().containsAll(allBlocks)
                        && second.requestedBlocks().containsAll(allBlocks));
                assertThat(first.requestedBlocks()).as("no block twice from the same peer").doesNotHaveDuplicates();
                assertThat(second.requestedBlocks()).doesNotHaveDuplicates();

                first.release();

                await().atMost(Duration.ofSeconds(60)).until(() -> second.cancelledBlocks().containsAll(allBlocks));
                runner.join(60_000);
                assertThat(runner.isAlive()).isFalse();
                assertThat(session.isComplete()).isTrue();
                assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin"))).isEqualTo(fixture.content);
                assertThat(first.cancelledBlocks()).as("the winner is never cancelled").isEmpty();
            }
        }
    }

    @Test
    @Timeout(120)
    void aBlockThatArrivesTwiceIsWrittenOnceAndTheDownloadIsByteIdentical() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .duplicatingBlocks()) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config(),
                        Logger.getLogger("endgame-dup"), new ManualPeriodic());
                Thread runner = run(session);

                runner.join(90_000);

                assertThat(runner.isAlive()).isFalse();
                assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin"))).isEqualTo(fixture.content);
                assertThat(session.getVerificationFailures()).isZero();
                assertThat(session.getDownloadState().getDownloadedBytes()).isEqualTo(fixture.content.length);
                assertThat(session.getDuplicateBlocksDiscarded())
                        .as("the second copy of each block is discarded; only the last block's copy can arrive too late")
                        .isGreaterThanOrEqualTo(3);
            }
        }
    }
}
