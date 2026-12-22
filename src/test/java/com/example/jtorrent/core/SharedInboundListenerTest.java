package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeLeecher;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** One listener, owned by the session manager, serves every torrent on the configured port. */
@Timeout(120)
class SharedInboundListenerTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private final FakeHttpTracker[] trackers = new FakeHttpTracker[3];
    private final FakeSeeder[] seeders = new FakeSeeder[3];
    private Config config;
    private TorrentSessionManager manager;
    private final TorrentFixture[] fixtures = new TorrentFixture[3];
    private final String[] hashes = new String[3];
    private int port;

    @BeforeEach
    void startThreeSeeds() throws Exception {
        port = TorrentFixture.freePort();
        config = new Config();
        config.setPort(port);
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        manager = new TorrentSessionManager(config);
        for (int i = 0; i < 3; i++) {
            trackers[i] = new FakeHttpTracker().withInterval(1800);
            Path dir = Files.createDirectories(tempDir.resolve("src" + i));
            fixtures[i] = TorrentFixture.create(dir, 2 + i, PIECE, trackers[i].announceUrl());
            seeders[i] = new FakeSeeder(fixtures[i].torrent.infoHash(), fixtures[i].content, PIECE);
            trackers[i].returningPeers(seeders[i].address());
            hashes[i] = manager.addTorrent(fixtures[i].torrentPath.toString(),
                    tempDir.resolve("dl" + i).toString());
        }
        for (String hash : hashes) {
            manager.startTorrent(hash);
        }
        await().atMost(Duration.ofSeconds(60)).until(() -> manager.getAllSessions().stream()
                .allMatch(s -> s.isRunning() && s.isComplete()));
        await().atMost(Duration.ofSeconds(30)).until(() -> canConnect());
    }

    @AfterEach
    void stop() {
        manager.shutdown();
        for (int i = 0; i < 3; i++) {
            seeders[i].close();
            trackers[i].close();
        }
    }

    private boolean canConnect() {
        try (Socket probe = new Socket()) {
            probe.connect(new InetSocketAddress("127.0.0.1", port), 1000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private boolean handshakeSucceeds(int torrent, String source) {
        try (FakeLeecher leecher = new FakeLeecher(fixtures[torrent].torrent.infoHash(), port, source)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @Test
    void inboundPeersOfEachTorrentReachTheSessionThatOwnsThatTorrent() throws Exception {
        try (FakeLeecher a = new FakeLeecher(fixtures[0].torrent.infoHash(), port);
                FakeLeecher b = new FakeLeecher(fixtures[1].torrent.infoHash(), port, "127.0.0.2");
                FakeLeecher c = new FakeLeecher(fixtures[2].torrent.infoHash(), port, "127.0.0.3")) {
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                for (int i = 0; i < 3; i++) {
                    assertThat(manager.getSession(hashes[i]).getConnectedPeerCount())
                            .as("peers of torrent " + i).isEqualTo(1);
                }
            });
            assertThat(manager.getSession(hashes[1]).getActivePeersSnapshot())
                    .extracting(p -> p.getAddress().getAddress().getHostAddress()).containsExactly("127.0.0.2");
            assertThat(manager.getSession(hashes[2]).getActivePeersSnapshot())
                    .extracting(p -> p.getAddress().getAddress().getHostAddress()).containsExactly("127.0.0.3");
        }
    }

    @Test
    void anIpv6ConnectionOnTheLoopbackReachesTheSessionThatOwnsTheTorrent() throws Exception {
        InetSocketAddress target = new InetSocketAddress(java.net.InetAddress.getByName("::1"), port);
        try (FakeLeecher leecher = new FakeLeecher(fixtures[1].torrent.infoHash(), target)) {
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                assertThat(manager.getSession(hashes[1]).getConnectedPeerCount()).isEqualTo(1);
                assertThat(manager.getSession(hashes[0]).getConnectedPeerCount()).isZero();
                assertThat(manager.getSession(hashes[2]).getConnectedPeerCount()).isZero();
            });
            assertThat(manager.getSession(hashes[1]).getActivePeersSnapshot())
                    .extracting(p -> p.getAddress().getAddress().getHostAddress()).containsExactly("0:0:0:0:0:0:0:1");
            leecher.sendInterested();
            await().atMost(Duration.ofSeconds(60)).until(leecher::isUnchoked);
            leecher.request(0, 0, PIECE);
            await().atMost(Duration.ofSeconds(30)).until(() -> leecher.bytesReceived() >= PIECE);
        }
    }

    @Test
    void eachInboundPeerCanDownloadItsOwnTorrentFromTheSharedPort() throws Exception {
        try (FakeLeecher leecher = new FakeLeecher(fixtures[2].torrent.infoHash(), port)) {
            leecher.sendInterested();
            await().atMost(Duration.ofSeconds(60)).until(leecher::isUnchoked);
            leecher.request(1, 0, PIECE);

            await().atMost(Duration.ofSeconds(30)).until(() -> leecher.bytesReceived() >= PIECE);
        }
    }

    @Test
    void aHandshakeForAnUnknownInfoHashIsClosed() throws Exception {
        byte[] unknown = new byte[20];
        java.util.Arrays.fill(unknown, (byte) 9);

        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10_000);
            com.example.jtorrent.peer.PeerConnection probe = new com.example.jtorrent.peer.PeerConnection(unknown,
                    new byte[20]);
            probe.accept(socket, 10_000);

            org.assertj.core.api.Assertions.assertThatThrownBy(probe::handshake).isInstanceOf(IOException.class);
        }
        assertThat(handshakeSucceeds(0, null)).as("the listener still serves known torrents").isTrue();
    }

    @Test
    void aBannedAddressIsRefusedBeforeItsHandshakeIsRead() throws Exception {
        manager.banPeer("127.0.0.5");

        try (Socket banned = new Socket()) {
            banned.bind(new InetSocketAddress("127.0.0.5", 0));
            banned.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            banned.setSoTimeout(10_000);
            // nothing is sent: a listener waiting for the handshake would leave this open until its own timeout
            assertThat(banned.getInputStream().read()).as("the connection is closed without a byte").isEqualTo(-1);
        }
        try (Socket allowed = new Socket()) {
            allowed.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            allowed.setSoTimeout(1500);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> allowed.getInputStream().read())
                    .as("an address that is not banned is waited on").isInstanceOf(java.net.SocketTimeoutException.class);
        }
        assertThat(handshakeSucceeds(0, "127.0.0.5")).isFalse();
    }

    @Test
    void thePerTorrentPeerLimitAppliesToInboundPeers() throws Exception {
        config.setMaxPeers(1);
        manager.applyConfigLimits();

        try (FakeLeecher first = new FakeLeecher(fixtures[0].torrent.infoHash(), port)) {
            await().atMost(Duration.ofSeconds(30)).until(() -> manager.getSession(hashes[0]).getConnectedPeerCount() == 1);

            assertThat(handshakeSucceeds(0, "127.0.0.2")).as("second peer of the same torrent").isFalse();
            assertThat(handshakeSucceeds(1, "127.0.0.2")).as("another torrent has its own budget").isTrue();
            assertThat(first.awaitClosed(1, TimeUnit.SECONDS)).as("the first peer is untouched").isFalse();
        }
    }

    @Test
    void theGlobalLimitAppliesToInboundPeers() throws Exception {
        manager.getConnectionManager().setMaxGlobalPeers(1);

        try (FakeLeecher first = new FakeLeecher(fixtures[0].torrent.infoHash(), port)) {
            await().atMost(Duration.ofSeconds(30)).until(() -> manager.getConnectionManager().getConnectionCount() == 1);

            assertThat(handshakeSucceeds(2, "127.0.0.2")).isFalse();
        }
    }

    @Test
    void onlyOneSocketListensOnThePort() throws Exception {
        try (java.net.ServerSocket other = new java.net.ServerSocket()) {
            other.setReuseAddress(false);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> other.bind(new InetSocketAddress(port)))
                    .as("the port is held by the manager").isInstanceOf(java.net.BindException.class);
        }
        assertThat(manager.getListenPort()).isEqualTo(port);
    }

    @Test
    void changingThePortInTheSettingsMovesTheListenerForAllTorrents() throws Exception {
        try (FakeLeecher onOldPort = new FakeLeecher(fixtures[0].torrent.infoHash(), port)) {
            await().atMost(Duration.ofSeconds(30)).until(() -> manager.getSession(hashes[0]).getConnectedPeerCount() == 1);
            int newPort = TorrentFixture.freePort();
            config.setPort(newPort);

            manager.applyConfigLimits();

            assertThat(manager.getListenPort()).isEqualTo(newPort);
            try (FakeLeecher onNewPort = new FakeLeecher(fixtures[1].torrent.infoHash(), newPort)) {
                await().atMost(Duration.ofSeconds(30))
                    .until(() -> manager.getSession(hashes[1]).getConnectedPeerCount() == 1);
                assertThat(onOldPort.awaitClosed(1, TimeUnit.SECONDS)).isFalse();
            }
            assertThat(canConnect()).as("the old port is released").isFalse();
        }
    }
}
