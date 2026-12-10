package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class TorrentSessionTrackerEventsTest {

    @TempDir
    Path tempDir;

    @Test
    @Timeout(90)
    void sessionAnnouncesStartedThenCompletedThenStoppedWithRealFigures() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Path source = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.create(source, 3, 16384, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, 16384)) {
                tracker.returningPeers(seeder.address());

                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(false);
                config.setStateDirectory(tempDir.resolve("state").toString());
                Path downloads = tempDir.resolve("downloads");
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), downloads, config,
                        Logger.getLogger("tracker-events"));

                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // failure shows up as missing events below
                    }
                }, "session-runner");
                runner.setDaemon(true);
                runner.start();
                runner.join(80_000);

                assertThat(runner.isAlive()).as("session finished the download and stopped").isFalse();
                assertThat(Files.readAllBytes(downloads.resolve("payload.bin"))).isEqualTo(fixture.content);

                var announces = tracker.announces();
                assertThat(tracker.events()).containsExactly("started", "completed", "stopped");

                assertThat(announces.get(0).uploaded()).isZero();
                assertThat(announces.get(0).downloaded()).isZero();
                assertThat(announces.get(0).left()).isEqualTo(3 * 16384L);
                assertThat(announces.get(1).left()).isZero();
                assertThat(announces.get(1).downloaded()).isEqualTo(3 * 16384L);
                assertThat(announces.get(2).left()).isZero();
                for (var announce : announces) {
                    assertThat(announce.peerId()).isEqualTo(session.getPeerId());
                }
            }
        }
    }
}
