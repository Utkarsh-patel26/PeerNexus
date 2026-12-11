package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.encryption.EncryptionMode;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** With encryption forced, the whole transfer runs over an encrypted connection and no plaintext one is made. */
class ForcedEncryptionIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void aForcedSessionDownloadsEverythingThroughEncryptedConnectionsOnly() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 6, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .encryption(EncryptionMode.ENABLED)) {
                tracker.returningPeers(seeder.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setEncryption(EncryptionMode.FORCED);
                config.setSeedAfterComplete(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                        Logger.getLogger("forced"), new ManualPeriodic());
                try (RunningSession running = new RunningSession(session)) {
                    await().atMost(Duration.ofSeconds(120)).until(session::isComplete);
                    assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin")))
                            .isEqualTo(fixture.content);
                    assertThat(seeder.encryptedConnections()).as("encrypted connections").isPositive();
                    assertThat(seeder.plaintextConnections()).as("plaintext connections").isZero();
                }
            }
        }
    }
}
