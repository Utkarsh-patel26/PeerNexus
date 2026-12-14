package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.persistence.DownloadState;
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

class TorrentSessionSeedingTest {

    private static final int PIECE = 16384;
    private static final int PIECES = 3;

    @TempDir
    Path tempDir;

    private Thread run(TorrentSession session) {
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // outcome is asserted through tracker events and state
            }
        }, "session-runner");
        runner.setDaemon(true);
        runner.start();
        return runner;
    }

    private Config config(Path stateDir, boolean seed) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(stateDir.toString());
        config.setSeedAfterComplete(seed);
        return config;
    }

    @Test
    @Timeout(120)
    void completedSessionKeepsSeedingAndReportsTheBytesItServedToTheTrackerAndToDisk() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Path source = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.create(source, PIECES, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Path stateDir = Files.createDirectories(tempDir.resolve("state"));
                Config config = config(stateDir, true);
                ManualPeriodic chokeTimer = new ManualPeriodic();
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(),
                        tempDir.resolve("downloads"), config, Logger.getLogger("seeding"), chokeTimer);
                Thread runner = run(session);

                await().atMost(Duration.ofSeconds(60)).until(() -> tracker.events().contains("completed"));
                assertThat(runner.isAlive()).as("session keeps running after completion").isTrue();
                assertThat(session.isRunning()).isTrue();
                assertThat(chokeTimer.periods()).as("unchoke round period").contains(10_000L);

                long served = (long) PIECES * PIECE;
                try (FakeLeecher leecher = new FakeLeecher(fixture.torrent.infoHash(), config.getPort())) {
                    leecher.sendInterested();
                    await().atMost(Duration.ofSeconds(30)).until(() -> {
                        chokeTimer.fire();
                        return leecher.isUnchoked();
                    });
                    for (int piece = 0; piece < PIECES; piece++) {
                        leecher.request(piece, 0, PIECE);
                    }
                    await().atMost(Duration.ofSeconds(30)).until(() -> leecher.bytesReceived() == served);
                }

                assertThat(session.getTotalUploadedBytes()).isEqualTo(served);
                session.stop();
                runner.join(15_000);
                assertThat(runner.isAlive()).isFalse();

                assertThat(tracker.events()).containsExactly("started", "completed", "stopped");
                assertThat(tracker.announces().get(2).uploaded()).as("uploaded sent with stopped")
                        .isEqualTo(served);
                assertThat(tracker.announces().get(1).uploaded()).as("nothing served yet at completion")
                        .isZero();

                DownloadState reloaded;
                try (var files = Files.list(stateDir)) {
                    Path stateFile = files.filter(p -> p.toString().endsWith(".state")).findFirst().orElseThrow();
                    reloaded = DownloadState.load(stateFile);
                }
                assertThat(reloaded.getUploadedBytes()).as("persisted after stop").isEqualTo(served);
            }
        }
    }

    @Test
    @Timeout(120)
    void withSeedAfterCompleteOffTheSessionStopsOnCompletion() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Path source = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.create(source, PIECES, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Config config = config(Files.createDirectories(tempDir.resolve("state")), false);
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(),
                        tempDir.resolve("downloads"), config, Logger.getLogger("no-seed"),
                        new ManualPeriodic());
                Thread runner = run(session);

                runner.join(90_000);

                assertThat(runner.isAlive()).isFalse();
                assertThat(session.isRunning()).isFalse();
                assertThat(tracker.events()).containsExactly("started", "completed", "stopped");
            }
        }
    }

    @Test
    @Timeout(120)
    void aPeerThatSaysItIsInterestedGetsAFreeSlotAtOnceWithoutWaitingForTheTenSecondRound() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Path source = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.create(source, PIECES, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Config config = config(Files.createDirectories(tempDir.resolve("state")), true);
                config.setUploadSlots(1);
                ManualPeriodic chokeTimer = new ManualPeriodic();
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(),
                        tempDir.resolve("downloads"), config, Logger.getLogger("at-once"), chokeTimer);
                run(session);
                await().atMost(Duration.ofSeconds(60)).until(() -> tracker.events().contains("completed"));

                try (FakeLeecher first = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(), "127.0.0.2");
                        FakeLeecher second = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(),
                                "127.0.0.3")) {
                    first.sendInterested();
                    // the choke round is never fired in this test: the unchoke must not wait for it
                    await().atMost(Duration.ofSeconds(30)).until(first::isUnchoked);
                    first.request(0, 0, PIECE);
                    await().atMost(Duration.ofSeconds(30)).until(() -> first.bytesReceived() == PIECE);

                    second.sendInterested();
                    await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10))
                            .until(() -> !second.isUnchoked());
                }
                session.stop();
            }
        }
    }

    @Test
    @Timeout(120)
    void theConfiguredNumberOfUploadSlotsPlusOneOptimisticSlotAreUnchoked() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Path source = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.create(source, PIECES, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Config config = config(Files.createDirectories(tempDir.resolve("state")), true);
                config.setUploadSlots(1);
                ManualPeriodic chokeTimer = new ManualPeriodic();
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(),
                        tempDir.resolve("downloads"), config, Logger.getLogger("slots"), chokeTimer);
                run(session);
                await().atMost(Duration.ofSeconds(60)).until(() -> tracker.events().contains("completed"));

                try (FakeLeecher a = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(), "127.0.0.2");
                        FakeLeecher b = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(), "127.0.0.3");
                        FakeLeecher c = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(), "127.0.0.4")) {
                    a.sendInterested();
                    b.sendInterested();
                    c.sendInterested();
                    await().atMost(Duration.ofSeconds(30)).until(() -> {
                        chokeTimer.fire();
                        return a.isUnchoked() || b.isUnchoked() || c.isUnchoked();
                    });
                    chokeTimer.fire();
                    chokeTimer.fire();

                    await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10)).until(() -> unchoked(a, b, c) == 2);
                    session.stop();
                }
            }
        }
    }

    private static int unchoked(FakeLeecher... leechers) {
        int count = 0;
        for (FakeLeecher leecher : leechers) {
            if (leecher.isUnchoked()) {
                count++;
            }
        }
        return count;
    }
}
