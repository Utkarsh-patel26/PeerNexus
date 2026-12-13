package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TestIdentity;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A peer found the ordinary way (here a tracker; the same holds for LAN discovery, the DHT and peer exchange, which
 * give an address and nothing else) that turns out to be a PeerNexus node is reconnected over Noise; any other peer is
 * left as it was.
 */
@Timeout(value = 180, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class NoiseEverywhereIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private interface Setup {
        FakeSeeder seeder(TorrentFixture fixture) throws Exception;
    }

    private void run(Setup setup, java.util.function.BiConsumer<FakeSeeder, TorrentSession> check) throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = setup.seeder(fixture)) {
                tracker.returningPeers(seeder.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                        Logger.getLogger("noise"), new ManualPeriodic());
                try (RunningSession running = new RunningSession(session)) {
                    await().atMost(Duration.ofSeconds(120)).until(session::isComplete);
                    assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin")))
                            .isEqualTo(fixture.content);
                    check.accept(seeder, session);
                }
            }
        }
    }

    @Test
    void aPeerThatNamesItselfIsReconnectedOverNoiseAndTheDataTravelsOnlyThere() throws Exception {
        run(fixture -> new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                        .noise(TestIdentity.sender(tempDir)).withMetadata(fixture.torrent.infoBytes()).namingItself(),
                (seeder, session) -> {
                    assertThat(seeder.noiseConnections()).as("the data connection").isPositive();
                    assertThat(seeder.plaintextConnections()).as("only the one that found out who it was").isEqualTo(1);
                    assertThat(session.noiseConnectionCount()).isPositive();
                });
    }

    @Test
    void aPeerThatDoesNotNameItselfStaysOnTheOrdinaryConnection() throws Exception {
        run(fixture -> new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                        .noise(TestIdentity.sender(tempDir)).withMetadata(fixture.torrent.infoBytes()),
                (seeder, session) -> {
                    assertThat(seeder.noiseConnections()).isZero();
                    assertThat(session.noiseConnectionCount()).isZero();
                });
    }

    @Test
    void aPeerThatNamesItselfButDoesNotAnswerNoiseIsStillDownloadedFromAsBefore() throws Exception {
        // it names an identity but has no Noise listener: the Noise attempt fails and the peer is dialled plainly
        run(fixture -> new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                        .withMetadata(fixture.torrent.infoBytes()).namingItselfAs(TestIdentity.sender(tempDir)),
                (seeder, session) -> {
                    assertThat(seeder.noiseConnections()).isZero();
                    assertThat(seeder.plaintextConnections()).isGreaterThanOrEqualTo(2);
                });
    }

    @Test
    void aPeerThatConnectedToUsAndNamesItselfIsNotDialledBackBecauseItsOwnerReconnectsOverNoise() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800);
                java.net.ServerSocket theirListener = new java.net.ServerSocket(0, 1,
                        java.net.InetAddress.getLoopbackAddress())) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 8, PIECE,
                    tracker.announceUrl());
            Path share = Files.createDirectories(tempDir.resolve("share"));
            Files.write(share.resolve("payload.bin"), fixture.content);
            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setSeedAfterComplete(true);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            com.example.jtorrent.core.TorrentSessionManager manager =
                    new com.example.jtorrent.core.TorrentSessionManager(config);
            try {
                String hash = manager.addTorrent(fixture.torrentPath.toString(), share.toString());
                manager.startTorrent(hash);
                await().atMost(Duration.ofSeconds(30)).until(manager.getSession(hash)::isComplete);
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);
                theirListener.setSoTimeout(1000);
                try (com.example.jtorrent.support.FakeLeecher leecher = new com.example.jtorrent.support.FakeLeecher(
                        fixture.torrent.infoHash(), manager.getListenPort())) {
                    leecher.sendNamingHandshake(java.util.HexFormat.of().formatHex(TestIdentity.sender(tempDir).nodeId()),
                            theirListener.getLocalPort());
                    leecher.sendInterested();
                    await().atMost(Duration.ofSeconds(30)).until(leecher::isUnchoked);

                    await().during(Duration.ofSeconds(4)).atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                        org.assertj.core.api.Assertions.assertThatThrownBy(theirListener::accept)
                                .as("nothing dials the address it named").isInstanceOf(java.net.SocketTimeoutException.class);
                        assertThat(leecher.awaitClosed(0, java.util.concurrent.TimeUnit.SECONDS))
                                .as("and its own connection stays").isFalse();
                    });
                }
            } finally {
                manager.shutdown();
            }
        }
    }
}
