package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.PieceCompletedEvent;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Hash checks of downloaded pieces are counted and announced (behaviour taken over from DownloadCoordinator). */
class TorrentSessionPieceEventsTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private final List<PieceCompletedEvent> events = new CopyOnWriteArrayList<>();
    private final Consumer<PieceCompletedEvent> listener = events::add;

    @Test
    @Timeout(120)
    void aBlockThatArrivesTwiceDoesNotAnnounceTheSamePieceTwice() throws Exception {
        EventBus.getInstance().subscribe(PieceCompletedEvent.class, listener);
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .duplicatingBlocks()) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = session(fixture);
                Thread runner = start(session);

                await().atMost(Duration.ofSeconds(60)).until(() -> events.size() >= 3);
                await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10)).until(() -> events.size() == 3);
                session.stop();
                runner.join(15_000);

                assertThat(events).extracting(PieceCompletedEvent::getPieceIndex).containsExactlyInAnyOrder(0, 1, 2);
                assertThat(session.getVerificationFailures()).isZero();
            }
        } finally {
            EventBus.getInstance().unsubscribe(PieceCompletedEvent.class, listener);
        }
    }

    @Test
    @Timeout(120)
    void everyVerifiedPieceIsAnnouncedAsValidAndNothingIsCountedAsFailed() throws Exception {
        EventBus.getInstance().subscribe(PieceCompletedEvent.class, listener);
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = session(fixture);
                Thread runner = start(session);

                await().atMost(Duration.ofSeconds(60)).until(() -> events.size() >= 3);
                session.stop();
                runner.join(15_000);

                assertThat(events).extracting(PieceCompletedEvent::getPieceIndex).containsExactlyInAnyOrder(0, 1, 2);
                assertThat(events).allMatch(PieceCompletedEvent::isHashValid);
                assertThat(events).allMatch(e -> Arrays.equals(e.getInfoHash(), fixture.torrent.infoHash()));
                assertThat(events).allMatch(e -> e.getPieceLength() == PIECE);
                assertThat(session.getVerificationFailures()).isZero();
            }
        } finally {
            EventBus.getInstance().unsubscribe(PieceCompletedEvent.class, listener);
        }
    }

    @Test
    @Timeout(120)
    void aPieceThatFailsItsHashCheckIsCountedAnnouncedAsInvalidAndRequestedAgain() throws Exception {
        EventBus.getInstance().subscribe(PieceCompletedEvent.class, listener);
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            byte[] corrupt = fixture.content.clone();
            corrupt[PIECE + 5] ^= 0x55; // inside piece 1
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), corrupt, PIECE)) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = session(fixture);
                Thread runner = start(session);

                await().atMost(Duration.ofSeconds(60)).until(() -> session.getVerificationFailures() >= 2);
                session.stop();
                runner.join(15_000);

                assertThat(events).anyMatch(e -> e.getPieceIndex() == 1 && !e.isHashValid());
                assertThat(events).filteredOn(e -> e.getPieceIndex() == 1).noneMatch(PieceCompletedEvent::isHashValid);
                assertThat(events).filteredOn(e -> e.getPieceIndex() != 1).allMatch(PieceCompletedEvent::isHashValid);
                assertThat(seeder.requestedPieces().stream().filter(p -> p == 1).count())
                        .as("the failed piece was asked for again").isGreaterThan(1);
            }
        } finally {
            EventBus.getInstance().unsubscribe(PieceCompletedEvent.class, listener);
        }
    }

    private TorrentSession session(TorrentFixture fixture) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                Logger.getLogger("events"), new ManualPeriodic());
    }

    private Thread start(TorrentSession session) {
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // stopped by the test
            }
        }, "events-runner");
        runner.setDaemon(true);
        runner.start();
        return runner;
    }
}
