package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.encryption.EncryptionMode;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeLeecher;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Message Stream Encryption on real connections: our listener, our outgoing connections and peers that lack it. */
@Timeout(120)
class EncryptionNetworkTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private TorrentSessionManager manager;

    @AfterEach
    void stop() {
        if (manager != null) {
            manager.shutdown();
        }
    }

    private Config config(EncryptionMode mode) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setEncryption(mode);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state" + System.nanoTime())).toString());
        return config;
    }

    private TorrentFixture fixture(String name, int pieces, FakeHttpTracker tracker) throws Exception {
        return TorrentFixture.create(Files.createDirectories(tempDir.resolve(name)), pieces, PIECE,
                tracker.announceUrl());
    }

    @Test
    void anEncryptedOutgoingConnectionReachesTheListenerAndExchangesBitTorrentMessages() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = fixture("a", 3, tracker);
            Config config = config(EncryptionMode.ENABLED);
            manager = new TorrentSessionManager(config);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                String hash = manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("dl").toString());
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(60)).until(() -> manager.getSession(hash).isComplete());
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);

                try (FakeLeecher leecher = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(),
                        EncryptionMode.ENABLED)) {
                    assertThat(leecher.isEncrypted()).isTrue();
                    leecher.sendInterested();
                    await().atMost(Duration.ofSeconds(60)).until(leecher::isUnchoked);
                    leecher.request(2, 0, PIECE);
                    await().atMost(Duration.ofSeconds(30)).until(() -> leecher.bytesReceived() >= PIECE);
                    assertThat(manager.getSession(hash).getConnectedPeerCount()).isEqualTo(1);
                }
            }
            tracker.close();
        }
    }

    @Test
    void withEnabledAPlaintextOnlyPeerIsReachedByFallingBack() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = fixture("a", 3, tracker);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"),
                        config(EncryptionMode.ENABLED), Logger.getLogger("mse"), new ManualPeriodic());
                Thread runner = run(session);

                await().atMost(Duration.ofSeconds(60)).until(session::isComplete);

                assertThat(seeder.plaintextConnections()).isPositive();
                assertThat(seeder.encryptedConnections()).isZero();
                session.stop();
                runner.join(15_000);
            }
        }
    }

    @Test
    void withEnabledAnEncryptionCapablePeerIsReachedEncrypted() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = fixture("a", 3, tracker);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .encryption(EncryptionMode.ENABLED)) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"),
                        config(EncryptionMode.ENABLED), Logger.getLogger("mse"), new ManualPeriodic());
                Thread runner = run(session);

                await().atMost(Duration.ofSeconds(60)).until(session::isComplete);

                assertThat(seeder.encryptedConnections()).isPositive();
                assertThat(seeder.plaintextConnections()).isZero();
                session.stop();
                runner.join(15_000);
            }
        }
    }

    @Test
    void withForcedAPlaintextOnlyPeerIsNeverUsed() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = fixture("a", 3, tracker);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"),
                        config(EncryptionMode.FORCED), Logger.getLogger("mse"), new ManualPeriodic());
                Thread runner = run(session);

                await().atMost(Duration.ofSeconds(30)).until(() -> !tracker.announces().isEmpty());
                await().during(Duration.ofSeconds(4)).atMost(Duration.ofSeconds(20))
                        .until(() -> seeder.requestedPieces().isEmpty() && seeder.plaintextConnections() == 0);

                assertThat(session.isComplete()).isFalse();
                session.stop();
                runner.join(15_000);
            }
        }
    }

    @Test
    void withForcedAnEncryptionCapablePeerStillWorks() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = fixture("a", 3, tracker);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .encryption(EncryptionMode.FORCED)) {
                tracker.returningPeers(seeder.address());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"),
                        config(EncryptionMode.FORCED), Logger.getLogger("mse"), new ManualPeriodic());
                Thread runner = run(session);

                await().atMost(Duration.ofSeconds(60)).until(session::isComplete);

                assertThat(seeder.encryptedConnections()).isPositive();
                session.stop();
                runner.join(15_000);
            }
        }
    }

    @Test
    void aListenerSetToForcedRefusesPlaintextPeers() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = fixture("a", 3, tracker);
            Config config = config(EncryptionMode.FORCED);
            manager = new TorrentSessionManager(config);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .encryption(EncryptionMode.FORCED)) {
                tracker.returningPeers(seeder.address());
                String hash = manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("dl").toString());
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(60)).until(() -> manager.getSession(hash).isComplete());
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);

                assertThatThrownBy(() -> new FakeLeecher(fixture.torrent.infoHash(), config.getPort(),
                        EncryptionMode.DISABLED)).isInstanceOf(IOException.class);
                try (FakeLeecher encrypted = new FakeLeecher(fixture.torrent.infoHash(), config.getPort(),
                        EncryptionMode.FORCED)) {
                    assertThat(encrypted.isEncrypted()).isTrue();
                }
            }
        }
    }

    @Test
    void aListenerSetToDisabledDoesNotTalkEncryption() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = fixture("a", 3, tracker);
            Config config = config(EncryptionMode.DISABLED);
            manager = new TorrentSessionManager(config);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                String hash = manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("dl").toString());
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(60)).until(() -> manager.getSession(hash).isComplete());
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);

                assertThatThrownBy(() -> new FakeLeecher(fixture.torrent.infoHash(), config.getPort(),
                        EncryptionMode.FORCED)).isInstanceOf(IOException.class);
            }
        }
    }

    @Test
    void anEncryptedRequestForATorrentThatIsNotServedIsClosed() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = fixture("a", 3, tracker);
            Config config = config(EncryptionMode.ENABLED);
            manager = new TorrentSessionManager(config);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                String hash = manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("dl").toString());
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(60)).until(() -> manager.getSession(hash).isComplete());
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);
                byte[] other = new byte[20];
                java.util.Arrays.fill(other, (byte) 7);

                assertThatThrownBy(() -> new FakeLeecher(other, config.getPort(), EncryptionMode.FORCED))
                        .isInstanceOf(IOException.class);
            }
        }
    }

    @Test
    void withTwoTorrentsAnEncryptedPeerReachesTheOneItAskedFor() throws Exception {
        Config config = config(EncryptionMode.ENABLED);
        manager = new TorrentSessionManager(config);
        try (FakeHttpTracker t0 = new FakeHttpTracker().withInterval(1800);
                FakeHttpTracker t1 = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture[] fixtures = {fixture("a", 3, t0), fixture("b", 4, t1)};
            FakeHttpTracker[] trackers = {t0, t1};
            String[] hashes = new String[2];
            java.util.List<FakeSeeder> seeders = new java.util.ArrayList<>();
            try {
                for (int i = 0; i < 2; i++) {
                    FakeSeeder seeder = new FakeSeeder(fixtures[i].torrent.infoHash(), fixtures[i].content, PIECE);
                    seeders.add(seeder);
                    trackers[i].returningPeers(seeder.address());
                    hashes[i] = manager.addTorrent(fixtures[i].torrentPath.toString(),
                            tempDir.resolve("dl" + i).toString());
                    manager.startTorrent(hashes[i]);
                }
                await().atMost(Duration.ofSeconds(60)).until(() -> manager.getAllSessions().stream()
                        .allMatch(s -> s.isRunning() && s.isComplete()));
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);

                try (FakeLeecher leecher = new FakeLeecher(fixtures[1].torrent.infoHash(), config.getPort(),
                        EncryptionMode.FORCED)) {
                    assertThat(leecher.isEncrypted()).isTrue();
                    await().atMost(Duration.ofSeconds(30)).until(
                            () -> manager.getSession(hashes[1]).getConnectedPeerCount() == 1);
                    assertThat(manager.getSession(hashes[0]).getConnectedPeerCount()).isZero();
                    leecher.sendInterested();
                    await().atMost(Duration.ofSeconds(60)).until(leecher::isUnchoked);
                    leecher.request(3, 0, PIECE);
                    await().atMost(Duration.ofSeconds(30)).until(() -> leecher.bytesReceived() >= PIECE);
                }
            } finally {
                seeders.forEach(FakeSeeder::close);
            }
        }
    }

    private Thread run(TorrentSession session) {
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // stopped by the test
            }
        }, "mse-runner");
        runner.setDaemon(true);
        runner.start();
        return runner;
    }
}
