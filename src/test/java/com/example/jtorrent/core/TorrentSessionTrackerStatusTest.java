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

/** A running session reports what its tracker really answered. */
@Timeout(90)
class TorrentSessionTrackerStatusTest {

    @TempDir
    Path tempDir;

    @Test
    void theTrackerTabDataShowsTheLiveAnswerOfTheTracker() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, 32768,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, 32768).gated()) {
                tracker.returningPeers(seeder.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                        Logger.getLogger("tracker-status"), new ManualPeriodic());
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // asserted through the status
                    }
                }, "session-runner");
                runner.setDaemon(true);
                runner.start();

                await().atMost(Duration.ofSeconds(30)).until(() -> session.getTrackerStatuses().stream()
                        .anyMatch(s -> s.state() == TrackerStatus.State.OK));
                TrackerStatus status = session.getTrackerStatuses().get(0);

                assertThat(status.url()).isEqualTo(tracker.announceUrl());
                assertThat(status.peers()).isEqualTo(1);
                assertThat(status.announces()).isGreaterThanOrEqualTo(1);
                assertThat(status.lastAnnounceMs()).isPositive();
                seeder.release();
                session.stop();
            }
        }
    }

    @Test
    void anUnreachableTrackerIsShownAsAnErrorWithTheReason() throws Exception {
        int deadPort = TorrentFixture.freePort();
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, 32768,
                "http://127.0.0.1:" + deadPort + "/announce");
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                Logger.getLogger("tracker-dead"), new ManualPeriodic());
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // asserted through the status
            }
        }, "session-runner");
        runner.setDaemon(true);
        runner.start();

        await().atMost(Duration.ofSeconds(30)).until(() -> session.getTrackerStatuses().stream()
                .anyMatch(s -> s.state() == TrackerStatus.State.FAILED));
        TrackerStatus status = session.getTrackerStatuses().stream()
                .filter(s -> s.state() == TrackerStatus.State.FAILED).findFirst().orElseThrow();

        assertThat(status.message()).isNotBlank();
        assertThat(status.peers()).isZero();
        session.stop();
    }
}
