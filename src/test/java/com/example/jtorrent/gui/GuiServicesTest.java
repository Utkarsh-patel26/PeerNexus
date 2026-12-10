package com.example.jtorrent.gui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.gui.presenter.PeerActionsPresenter;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What the GUI hands every download: one config, one session manager, one limiter, one ban list. */
class GuiServicesTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private GuiServices services;

    @AfterEach
    void tearDown() {
        if (services != null) {
            java.util.List<TorrentSession> all = new java.util.ArrayList<>(services.sessions().getAllSessions());
            // a session that is still starting would outlive the stop and keep its files open
            await().atMost(Duration.ofSeconds(60)).until(() -> all.stream().allMatch(TorrentSession::isRunning));
            services.shutdown();
            await().atMost(Duration.ofSeconds(60)).until(() -> all.stream().noneMatch(TorrentSession::isRunning));
        }
    }

    private Path configFile() {
        return tempDir.resolve("config.json");
    }

    private void saveConfig(java.util.function.Consumer<Config> change) throws Exception {
        Config config = new Config();
        config.setDhtEnabled(false);
        config.setPort(TorrentFixture.freePort());
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        change.accept(config);
        new ConfigStore(configFile()).save(config);
    }

    @Test
    @Timeout(60)
    void aValueSavedInTheConfigFileIsTheOneAGuiSessionUses() throws Exception {
        saveConfig(c -> {
            c.setMaxPeers(7);
            c.setMaxDownloadBytesPerSec(120 * 1024);
        });
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("a")), 3, PIECE,
                    tracker.announceUrl());

            services = GuiServices.open(configFile());
            TorrentSession session = services.addDownload(fixture.torrentPath.toString(),
                    tempDir.resolve("dl").toString());

            assertThat(services.config().getMaxPeers()).isEqualTo(7);
            assertThat(session.getConfig()).as("the very same instance").isSameAs(services.config());
            assertThat(session.getConfig().getMaxPeers()).isEqualTo(7);
            assertThat(session.getBandwidthLimiter().getGlobalDownloadLimit()).isEqualTo(120 * 1024);
        }
    }

    @Test
    @Timeout(60)
    void twoGuiSessionsShareOneGlobalLimiter() throws Exception {
        saveConfig(c -> { });
        try (FakeHttpTracker t1 = new FakeHttpTracker().withInterval(1800);
                FakeHttpTracker t2 = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture f1 = TorrentFixture.create(Files.createDirectories(tempDir.resolve("a")), 3, PIECE,
                    t1.announceUrl());
            TorrentFixture f2 = TorrentFixture.create(Files.createDirectories(tempDir.resolve("b")), 4, PIECE,
                    t2.announceUrl());
            services = GuiServices.open(configFile());

            TorrentSession first = services.addDownload(f1.torrentPath.toString(), tempDir.resolve("dl").toString());
            TorrentSession second = services.addDownload(f2.torrentPath.toString(), tempDir.resolve("dl").toString());

            assertThat(first.getBandwidthLimiter()).isNotNull().isSameAs(second.getBandwidthLimiter())
                    .isSameAs(services.sessions().getBandwidthLimiter());
            services.sessions().setSpeedLimits(50_000, 60_000);
            assertThat(second.getBandwidthLimiter().getGlobalDownloadLimit()).isEqualTo(60_000);
            assertThat(first.getBandwidthLimiter().getGlobalUploadLimit()).isEqualTo(50_000);
        }
    }

    @Test
    @Timeout(120)
    void banningFromOneTorrentsPeerListDisconnectsTheSameIpInASecondTorrent() throws Exception {
        saveConfig(c -> { });
        try (FakeHttpTracker t1 = new FakeHttpTracker().withInterval(1800);
                FakeHttpTracker t2 = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture f1 = TorrentFixture.create(Files.createDirectories(tempDir.resolve("a")), 3, PIECE,
                    t1.announceUrl());
            TorrentFixture f2 = TorrentFixture.create(Files.createDirectories(tempDir.resolve("b")), 4, PIECE,
                    t2.announceUrl());
            try (FakeSeeder s1 = new FakeSeeder(f1.torrent.infoHash(), f1.content, PIECE).stalling();
                    FakeSeeder s2 = new FakeSeeder(f2.torrent.infoHash(), f2.content, PIECE).stalling()) {
                t1.returningPeers(s1.address());
                t2.returningPeers(s2.address());
                services = GuiServices.open(configFile());
                TorrentSession first = services.addDownload(f1.torrentPath.toString(), tempDir.resolve("d1").toString());
                TorrentSession second = services.addDownload(f2.torrentPath.toString(), tempDir.resolve("d2").toString());
                assertThat(s1.awaitHandshake(60, TimeUnit.SECONDS)).isTrue();
                assertThat(s2.awaitHandshake(60, TimeUnit.SECONDS)).isTrue();
                await().atMost(Duration.ofSeconds(30)).until(() -> !first.getActivePeersSnapshot().isEmpty()
                        && !second.getActivePeersSnapshot().isEmpty());

                // the user bans the peer shown in the FIRST torrent's peer list
                PeerActionsPresenter.Outcome outcome = new PeerActionsPresenter(services.peerControl(first))
                        .ban("127.0.0.1:" + s1.address().getPort());

                assertThat(outcome.ok()).isTrue();
                assertThat(s1.awaitDisconnect(10, TimeUnit.SECONDS)).as("first torrent's peer closed").isTrue();
                assertThat(s2.awaitDisconnect(10, TimeUnit.SECONDS)).as("same IP in the second torrent closed").isTrue();
                assertThat(second.getActivePeersSnapshot()).isEmpty();
            }
        }
    }
}
