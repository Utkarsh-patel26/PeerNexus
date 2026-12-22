package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.TorrentFixture;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Changing the DHT port, the bootstrap nodes or the on/off switch in the settings restarts the running DHT node. */
@Timeout(120)
class DhtRestartTest {

    @TempDir
    Path tempDir;

    private FakeHttpTracker tracker;
    private Config config;
    private TorrentSessionManager manager;
    private TorrentSession session;
    private int firstPort;

    @BeforeEach
    void setUp() throws Exception {
        tracker = new FakeHttpTracker().withInterval(1800);
        firstPort = freeUdpPort();
        config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(true);
        config.setListenAddress("127.0.0.1");
        config.setDhtPort(firstPort);
        config.setDhtBootstrapNodes(List.of());
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        manager = new TorrentSessionManager(config);
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, 16384,
                tracker.announceUrl());
        String hash = manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("dl").toString());
        manager.startTorrent(hash);
        session = manager.getSession(hash);
        await().atMost(Duration.ofSeconds(30)).until(() -> session.getDhtPort() == firstPort);
    }

    @AfterEach
    void tearDown() {
        manager.shutdown();
        tracker.close();
    }

    private static int freeUdpPort() throws Exception {
        try (DatagramSocket socket = new DatagramSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static boolean udpPortIsFree(int port) {
        try (DatagramSocket socket = new DatagramSocket(port)) {
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    @Test
    void theNodeBeginsOnTheConfiguredPort() {
        assertThat(udpPortIsFree(firstPort)).as("the node holds the port").isFalse();
    }

    @Test
    void changingTheDhtPortRebindsTheNodeAndReleasesTheOldPort() throws Exception {
        int secondPort = freeUdpPort();

        config.setDhtPort(secondPort);
        manager.applyConfigLimits();

        await().atMost(Duration.ofSeconds(30)).until(() -> session.getDhtPort() == secondPort);
        assertThat(udpPortIsFree(firstPort)).as("old port released").isTrue();
        assertThat(udpPortIsFree(secondPort)).as("new port held").isFalse();
    }

    @Test
    void changingTheBootstrapNodesBootstrapsTheNodeFromTheNewOnes() throws Exception {
        try (DhtNode other = new DhtNode(freeUdpPort())) {
            InetSocketAddress otherAddress = new InetSocketAddress("127.0.0.1", other.getPort());
            assertThat(session.getDhtWorkingNodes()).doesNotContain(otherAddress);

            config.setDhtBootstrapNodes(List.of("127.0.0.1:" + other.getPort()));
            manager.applyConfigLimits();

            await().atMost(Duration.ofSeconds(30)).until(() -> session.getDhtWorkingNodes().contains(otherAddress));
            assertThat(session.getDhtPort()).as("same port, node restarted or re-bootstrapped").isEqualTo(firstPort);

            int generation = session.getDhtGeneration();
            config.setDhtBootstrapNodes(List.of());
            manager.applyConfigLimits();
            await().atMost(Duration.ofSeconds(10)).until(() -> session.getDhtGeneration() > generation);
            assertThat(session.getDhtWorkingNodes()).doesNotContain(otherAddress);
        }
    }

    @Test
    void switchingDhtOffClosesTheNodeAndSwitchingItOnStartsANewOne() throws Exception {
        config.setDhtEnabled(false);
        manager.applyConfigLimits();

        await().atMost(Duration.ofSeconds(30)).until(() -> session.getDhtPort() == 0);
        assertThat(udpPortIsFree(firstPort)).isTrue();

        config.setDhtEnabled(true);
        manager.applyConfigLimits();

        await().atMost(Duration.ofSeconds(30)).until(() -> session.getDhtPort() == firstPort);
    }

    @Test
    void sharedDhtMovesToTheReplacementSocketEvenWhenThePortIsUnchanged() {
        config.setDhtPort(config.getPort());
        manager.applyConfigLimits();
        await().atMost(Duration.ofSeconds(10)).until(() -> session.getDhtPort() == config.getPort());
        int generation = session.getDhtGeneration();
        config.setListenAddress("127.0.0.2");
        manager.applyConfigLimits();
        await().atMost(Duration.ofSeconds(10)).until(() -> session.getDhtGeneration() > generation);
        assertThat(session.getDhtPort()).isEqualTo(config.getPort());
    }

    @Test
    void anUnchangedConfigurationLeavesTheNodeAlone() throws Exception {
        int before = session.getDhtGeneration();

        manager.applyConfigLimits();
        manager.applyConfigLimits();

        assertThat(session.getDhtGeneration()).isEqualTo(before).isEqualTo(1);
        assertThat(session.getDhtPort()).isEqualTo(firstPort);
    }
}
