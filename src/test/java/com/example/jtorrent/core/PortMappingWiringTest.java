package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.network.PortMappingService.Endpoints;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeIgdGateway;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The session manager opens its listening ports on the router when UPnP is enabled in the configuration. */
@Timeout(120)
class PortMappingWiringTest {

    @TempDir
    Path tempDir;

    private FakeIgdGateway igd;
    private FakeHttpTracker tracker;
    private Config config;
    private TorrentSessionManager manager;
    private ManualPeriodic runner;
    private String hash;

    @BeforeEach
    void setUp() throws Exception {
        igd = new FakeIgdGateway();
        tracker = new FakeHttpTracker().withInterval(1800);
        config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        manager = new TorrentSessionManager(config);
        runner = new ManualPeriodic();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        manager.usePortMapping(new Endpoints("127.0.0.1", igd.ssdpPort(), 300, 2000, () -> Optional.of(loopback),
                1, 1, 100), runner);
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, 16384,
                tracker.announceUrl());
        hash = manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("dl").toString());
    }

    @AfterEach
    void tearDown() {
        manager.shutdown();
        igd.close();
        tracker.close();
    }

    private List<String> adds() {
        return igd.calls("AddPortMapping").stream().map(c -> c.protocol() + " " + c.internalPort()).toList();
    }

    @Test
    void nothingIsMappedWhileUpnpIsDisabled() throws Exception {
        manager.startTorrent(hash);

        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10))
                .until(() -> igd.searches().isEmpty() && igd.calls().isEmpty());
        assertThat(runner.scheduledCount()).isZero();
    }

    @Test
    void theListenPortIsMappedWhenUpnpIsEnabledAndDeletedOnShutdown() throws Exception {
        config.setUpnpEnabled(true);

        manager.startTorrent(hash);

        await().atMost(Duration.ofSeconds(30)).until(() -> adds().size() == 1);
        assertThat(adds()).containsExactly("TCP " + config.getPort());
        manager.shutdown();
        assertThat(igd.calls("DeletePortMapping")).extracting(c -> c.protocol() + " " + c.externalPort())
                .containsExactly("TCP " + config.getPort());
    }

    @Test
    void theDhtUdpPortIsMappedToo() throws Exception {
        config.setUpnpEnabled(true);
        config.setDhtEnabled(true);
        config.setDhtPort(TorrentFixture.freePort());
        config.setDhtBootstrapNodes(List.of());

        manager.startTorrent(hash);

        await().atMost(Duration.ofSeconds(30)).until(() -> adds().size() == 2);
        assertThat(adds()).containsExactlyInAnyOrder("TCP " + config.getPort(), "UDP " + config.getDhtPort());
    }

    @Test
    void changingThePortMovesTheMappingAndTurningUpnpOffRemovesIt() throws Exception {
        config.setUpnpEnabled(true);
        manager.startTorrent(hash);
        await().atMost(Duration.ofSeconds(30)).until(() -> adds().size() == 1);
        int oldPort = config.getPort();
        int newPort = TorrentFixture.freePort();

        config.setPort(newPort);
        manager.applyConfigLimits();

        await().atMost(Duration.ofSeconds(30)).until(() -> adds().size() == 2);
        assertThat(adds()).containsExactly("TCP " + oldPort, "TCP " + newPort);
        assertThat(igd.calls("DeletePortMapping")).extracting(c -> c.externalPort()).containsExactly("" + oldPort);

        config.setUpnpEnabled(false);
        manager.applyConfigLimits();

        await().atMost(Duration.ofSeconds(30)).until(() -> igd.calls("DeletePortMapping").size() == 2);
        assertThat(igd.calls("DeletePortMapping").get(1).externalPort()).isEqualTo("" + newPort);
    }
}
