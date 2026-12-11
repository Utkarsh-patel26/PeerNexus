package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakePexPeer;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The tracker names one peer that has nothing; that peer tells us (ut_pex) about the seeder, which supplies the file. */
class PexIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void aSeederLearnedOnlyThroughPeerExchangeSuppliesTheFile() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE);
                    FakePexPeer introducer = new FakePexPeer(fixture.torrent.infoHash(), true)) {
                tracker.returningPeers(introducer.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setPexEnabled(true);
                config.setSeedAfterComplete(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                        Logger.getLogger("pex"), new ManualPeriodic());
                try (RunningSession running = new RunningSession(session)) {
                    await().atMost(Duration.ofSeconds(60)).until(() -> !introducer.clientHandshakes().isEmpty());
                    await().atMost(Duration.ofSeconds(60)).until(() -> {
                        try {
                            introducer.sendPex(List.of(seeder.address()), List.of());
                            return seeder.awaitHandshake(1, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (Exception e) {
                            return false;
                        }
                    });
                    await().atMost(Duration.ofSeconds(120)).until(session::isComplete);
                    assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin")))
                            .isEqualTo(fixture.content);
                    assertThat(seeder.bytesServed()).isEqualTo(fixture.content.length);
                }
            }
        }
    }
}
