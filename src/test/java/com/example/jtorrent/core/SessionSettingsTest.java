package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

/** The settings of the dialog reach a real running session: queue size, piece timeout, connection timeout, DHT. */
class SessionSettingsTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private Config config() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    private Thread run(TorrentSession session) {
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // stopped by the test
            }
        }, "settings-runner");
        runner.setDaemon(true);
        runner.start();
        return runner;
    }

    private TorrentSession session(TorrentFixture fixture, Config config) throws Exception {
        return new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                Logger.getLogger("settings"), new ManualPeriodic());
    }

    @Test
    @Timeout(120)
    void theRequestQueueSizeLimitsHowManyBlocksAreAskedOfOnePeer() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 12, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).gated()) {
                tracker.returningPeers(seeder.address());
                Config config = config();
                config.setRequestQueueSize(2);
                TorrentSession session = session(fixture, config);
                Thread runner = run(session);

                await().atMost(Duration.ofSeconds(60)).until(() -> seeder.requestedPieces().size() >= 2);
                await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10))
                        .until(() -> seeder.requestedPieces().size() == 2);
                session.stop();
                runner.join(15_000);
            }
        }
    }

    @Test
    @Timeout(120)
    void thePieceTimeoutDecidesWhenAnUnansweredBlockIsAskedForAgain() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 12, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).gated()) {
                tracker.returningPeers(seeder.address());
                Config config = config();
                config.setRequestQueueSize(2);
                config.setPieceTimeout(300);
                TorrentSession session = session(fixture, config);
                Thread runner = run(session);

                // the 15 s default would not get here in time; a 300 ms setting does
                await().atMost(Duration.ofSeconds(10)).until(() -> seeder.requestedPieces().size() > 2);
                session.stop();
                runner.join(15_000);
            }
        }
    }

    @Test
    @Timeout(120)
    void theConnectionTimeoutIsWhatAnOutgoingPeerConnectionIsGiven() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            InetSocketAddress peerAddress = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
            tracker.returningPeers(peerAddress);
            Config config = config();
            config.setConnectionTimeoutMs(2345);
            TorrentSession session = session(fixture, config);
            List<PeerConnection> created = new CopyOnWriteArrayList<>();
            session.setPeerConnectionFactory((infoHash, peerId) -> {
                PeerConnection connection = Mockito.spy(new PeerConnection(infoHash, peerId));
                try {
                    Mockito.doThrow(new java.io.IOException("no network in this test")).when(connection)
                            .connect(Mockito.any(), Mockito.anyInt());
                } catch (java.io.IOException e) {
                    throw new IllegalStateException(e);
                }
                created.add(connection);
                return connection;
            });
            Thread runner = run(session);
            try {
                // The factory publishes the spy before the worker configures and connects it.
                await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
                    assertThat(created).isNotEmpty();
                    Mockito.verify(created.get(0)).connect(peerAddress, 2345);
                });
            } finally {
                session.stop();
                runner.join(15_000);
            }
        }
    }

    @Test
    @Timeout(120)
    void theDhtPortAndBootstrapNodesAreWhatTheDhtNodeUses() throws Exception {
        try (DatagramSocket bootstrap = new DatagramSocket(0, InetAddress.getLoopbackAddress());
                FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            int dhtPort;
            try (DatagramSocket probe = new DatagramSocket(0)) {
                dhtPort = probe.getLocalPort();
            }
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            Config config = config();
            config.setDhtEnabled(true);
            config.setDhtPort(dhtPort);
            config.setDhtBootstrapNodes(List.of("127.0.0.1:" + bootstrap.getLocalPort()));
            TorrentSession session = session(fixture, config);
            Thread runner = run(session);
            try {
                bootstrap.setSoTimeout(30_000);
                DatagramPacket packet = new DatagramPacket(new byte[2048], 2048);
                bootstrap.receive(packet);

                assertThat(packet.getPort()).as("the query comes from the configured DHT port").isEqualTo(dhtPort);
                assertThat(new String(packet.getData(), 0, packet.getLength(), StandardCharsets.ISO_8859_1))
                        .contains("1:y1:q");
            } finally {
                session.stop();
                runner.join(15_000);
            }
        }
    }
}
