package com.example.jtorrent.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.app.SettingsPresenter.Form;
import com.example.jtorrent.app.SettingsPresenter.Result;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The settings dialog's logic: load, validate, apply to the running app, save, and read back from the file. */
@org.junit.jupiter.api.Timeout(value = 90, threadMode = org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD)
class SettingsPresenterTest {

    @TempDir
    Path tempDir;

    private AppServices services;
    private SettingsPresenter presenter;
    private Logger.LogLevel levelBefore;
    private Path logFileBefore;

    @BeforeEach
    void setUp() throws Exception {
        levelBefore = Logger.getGlobalLevel();
        logFileBefore = Logger.getLogFile();
        Config initial = new Config();
        initial.setListenAddress("127.0.0.1");
        initial.setLsdEnabled(false);
        initial.setStateDirectory(tempDir.resolve("state").toString());
        initial.setDownloadDirectory(tempDir.resolve("dl").toString());
        initial.setStreamPort(TorrentFixture.freePort());
        new ConfigStore(tempDir.resolve("config.json")).save(initial);
        services = AppServices.open(tempDir.resolve("config.json"));
        presenter = new SettingsPresenter(services);
    }

    @AfterEach
    void tearDown() {
        services.shutdown();
        Logger.setGlobalLevel(levelBefore);
        Logger.setLogFile(logFileBefore);
    }

    private Config fileOnDisk() throws Exception {
        return new ConfigStore(tempDir.resolve("config.json")).load();
    }

    /** A form with every field changed and valid. */
    private Form changed() throws Exception {
        return new Form("40500", "33", "12", true, "100", "200", "7", false, "40501",
                "a.example:6881\n  b.example:1234 \n\n", tempDir.resolve("new-dl").toString(),
                tempDir.resolve("new-state").toString(), false, false, "debug",
                tempDir.resolve("logs").resolve("x.log").toString(), "45", "9",
                String.valueOf(TorrentFixture.freePort()), "forced", "4", "6", "8", true);
    }

    @Test
    void loadShowsTheValuesOfTheSharedConfigInTheUnitsOfTheDialog() {
        Config config = services.config();
        config.setConnectionTimeoutMs(7000);
        config.setPieceTimeout(20_000);
        config.setMaxUploadBytesPerSec(300 * 1024);
        config.setDhtBootstrapNodes(java.util.List.of("x:1", "y:2"));
        config.setLogFile(null);

        Form form = presenter.load();

        assertThat(form.connectionTimeoutSeconds()).isEqualTo("7");
        assertThat(form.pieceTimeoutSeconds()).isEqualTo("20");
        assertThat(form.maxUploadKBps()).isEqualTo("300");
        assertThat(form.bootstrapNodes()).isEqualTo("x:1\ny:2");
        assertThat(form.logFile()).isEmpty();
        assertThat(form.port()).isEqualTo(String.valueOf(config.getPort()));
        assertThat(form.autoStart()).isTrue();
        assertThat(form.checkForUpdates()).as("the app asks nobody for updates until told to").isFalse();
        assertThat(form.seedAfterComplete()).isTrue();
        assertThat(form.upnpEnabled()).isFalse();
        assertThat(form.requestQueueSize()).isEqualTo("15");
        assertThat(form.maxActiveDownloads()).isEqualTo("3");
        assertThat(form.maxActiveSeeds()).isEqualTo("5");
        assertThat(form.maxActiveTorrents()).isEqualTo("0");
        assertThat(form.encryption()).isEqualTo("disabled");
        config.setEncryption(com.example.jtorrent.encryption.EncryptionMode.ENABLED);
        assertThat(presenter.load().encryption()).isEqualTo("enabled");
    }

    @Test
    void applyingTheLoadedFormChangesNothing() throws Exception {
        String before = services.config().toJson();

        Result result = presenter.apply(presenter.load());

        assertThat(result.ok()).as(result.errors().toString()).isTrue();
        assertThat(services.config().toJson()).isEqualTo(before);
        assertThat(fileOnDisk().toJson()).isEqualTo(before);
    }

    @Test
    void everyChangedSettingIsSavedAndReadBackFromTheFile() throws Exception {
        Form form = changed();
        Result result = presenter.apply(form);

        assertThat(result.ok()).as(result.errors().toString()).isTrue();
        Config saved = fileOnDisk();
        assertThat(saved.getPort()).isEqualTo(40500);
        assertThat(saved.getMaxPeers()).isEqualTo(33);
        assertThat(saved.getConnectionTimeoutMs()).isEqualTo(12_000);
        assertThat(saved.isUpnpEnabled()).isTrue();
        assertThat(saved.getMaxUploadBytesPerSec()).isEqualTo(100 * 1024);
        assertThat(saved.getMaxDownloadBytesPerSec()).isEqualTo(200 * 1024);
        assertThat(saved.getUploadSlots()).isEqualTo(7);
        assertThat(saved.isDhtEnabled()).isFalse();
        assertThat(saved.getDhtPort()).isEqualTo(40501);
        assertThat(saved.getDhtBootstrapNodes()).containsExactly("a.example:6881", "b.example:1234");
        assertThat(saved.getDownloadDirectory()).isEqualTo(tempDir.resolve("new-dl").toString());
        assertThat(saved.getStateDirectory()).isEqualTo(tempDir.resolve("new-state").toString());
        assertThat(saved.isAutoStart()).isFalse();
        assertThat(saved.isCheckForUpdates()).as("the choice reaches the file the desktop app reads").isTrue();
        assertThat(saved.isSeedAfterComplete()).isFalse();
        assertThat(saved.getLogLevel()).isEqualTo("DEBUG");
        assertThat(saved.getLogFile()).isEqualTo(tempDir.resolve("logs").resolve("x.log").toString());
        assertThat(saved.getEncryption()).isEqualTo(com.example.jtorrent.encryption.EncryptionMode.FORCED);
        assertThat(saved.getPieceTimeout()).isEqualTo(45_000);
        assertThat(saved.getRequestQueueSize()).isEqualTo(9);
        assertThat(saved.getMaxActiveDownloads()).isEqualTo(4);
        assertThat(saved.getMaxActiveSeeds()).isEqualTo(6);
        assertThat(saved.getMaxActiveTorrents()).isEqualTo(8);
        assertThat(saved.getStreamPort()).isEqualTo(Integer.parseInt(form.streamPort()));
        assertThat(services.config().toJson()).as("the shared config is the saved one").isEqualTo(saved.toJson());
    }

    @Test
    void profileSwitchSurvivesFurtherSavesAndCanBeCancelledBeforeRestart() throws Exception {
        Form original = presenter.load();
        Form proposed = changed();
        Result result = presenter.apply(proposed);
        assertThat(result.ok()).isTrue();
        assertThat(result.message()).contains("Restart");
        assertThat(presenter.load().stateDirectory()).isEqualTo(proposed.stateDirectory());
        assertThat(presenter.apply(presenter.load()).ok()).isTrue();
        services.store().save(services.config());
        assertThat(services.config().copy().getStateDirectory()).isEqualTo(original.stateDirectory());
        assertThat(fileOnDisk().getStateDirectory()).isEqualTo(proposed.stateDirectory());
        assertThat(presenter.apply(original).ok()).isTrue();
        assertThat(fileOnDisk().getStateDirectory()).isEqualTo(original.stateDirectory());
    }

    @Test
    void speedLimitsReachTheSharedLimiterWhileTheAppRuns() throws Exception {
        presenter.apply(changed());

        assertThat(services.sessions().getBandwidthLimiter().getGlobalUploadLimit()).isEqualTo(100 * 1024);
        assertThat(services.sessions().getBandwidthLimiter().getGlobalDownloadLimit()).isEqualTo(200 * 1024);
    }

    @Test
    void peerLimitsReachTheTorrentsThatAreAlreadyRunning() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800);
             var router = new com.example.jtorrent.dht.DhtNode(com.example.jtorrent.dht.DhtSettings.loopback());
             var gateway = new com.example.jtorrent.support.FakeIgdGateway()) {
            services.config().setDhtBootstrapNodes(java.util.List.of("127.0.0.1:" + router.getPort()));
            services.sessions().usePortMapping(new com.example.jtorrent.network.PortMappingService.Endpoints(
                    "127.0.0.1", gateway.ssdpPort(), 300, 1000, java.util.Optional::empty, 1, 1, 100),
                    new com.example.jtorrent.support.ManualPeriodic());
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, 16384,
                    tracker.announceUrl());
            TorrentSession session = services.addDownload(fixture.torrentPath.toString(),
                    tempDir.resolve("dl").toString());
            String hash = fixture.torrent.infoHashHex();
            await().atMost(Duration.ofSeconds(60)).until(() -> session.isRunning()
                    && session.getTorrentFile() != null && session.getDownloadState() != null
                    && !tracker.announces().isEmpty()); // announced: from here on a stop saves the state
            Form form = changed();

            Result result = presenter.apply(form);

            assertThat(result.ok()).as(result.errors().toString()).isTrue();
            assertThat(services.sessions().getConnectionManager().getMaxPeersPerTorrent(hash)).isEqualTo(33);
            session.stop();
            assertThat(gateway.searches()).isEmpty();
            assertThat(gateway.calls()).isEmpty();
            assertThat(tempDir.resolve("state").resolve(hash + ".state")).isNotEmptyFile();
            assertThat(tempDir.resolve("new-state")).doesNotExist();
            assertThat(fileOnDisk().getStateDirectory()).isEqualTo(form.stateDirectory());
        }
    }

    @Test
    void theLogLevelAndFileTakeEffectAtOnce() throws Exception {
        presenter.apply(changed());

        assertThat(Logger.getGlobalLevel()).isEqualTo(Logger.LogLevel.DEBUG);
        assertThat(Logger.getLogFile()).isEqualTo(tempDir.resolve("logs").resolve("x.log"));
    }

    @Test
    void theStreamServerMovesToTheNewPort() throws Exception {
        int before = services.streaming().getPort();
        Form form = changed();

        Result result = presenter.apply(form);

        assertThat(result.ok()).as(result.errors().toString()).isTrue();
        assertThat(services.streaming().getPort()).isNotEqualTo(before).isEqualTo(Integer.parseInt(form.streamPort()));
    }

    @Test
    void invalidValuesAreRejectedPerFieldAndNothingIsChangedOrSaved() throws Exception {
        String before = services.config().toJson();
        Form good = changed();
        Form bad = new Form("80", "0", "abc", true, "-1", "x", "0", true, "99999", "no-port-here",
                "", " ", true, true, "LOUD", "", "0", "501", "70000", "sometimes", "-1", "x", "1001", false);

        Result result = presenter.apply(bad);

        assertThat(result.ok()).isFalse();
        assertThat(result.errors()).containsOnlyKeys("port", "maxPeers", "connectionTimeout", "maxUpload",
                "maxDownload", "uploadSlots", "dhtPort", "bootstrapNodes", "downloadDirectory", "stateDirectory",
                "logLevel", "pieceTimeout", "requestQueueSize", "streamPort", "encryption", "maxActiveDownloads", "maxActiveSeeds",
                "maxActiveTorrents");
        assertThat(result.errors().get("port")).isEqualTo("Port must be between 1024 and 65535");
        assertThat(result.errors().get("connectionTimeout")).isEqualTo("Connection timeout must be a whole number");
        assertThat(result.errors().get("bootstrapNodes"))
                .isEqualTo("Bootstrap node \"no-port-here\" must look like host:port");
        assertThat(result.errors().get("encryption"))
                .isEqualTo("Encryption must be one of disabled, enabled, forced");
        assertThat(result.errors().get("logLevel"))
                .isEqualTo("Log level must be one of TRACE, DEBUG, INFO, WARN, ERROR");
        assertThat(services.config().toJson()).isEqualTo(before);
        assertThat(fileOnDisk().toJson()).isEqualTo(before);
        assertThat(presenter.apply(good).ok()).as("a good form still works afterwards").isTrue();
    }

    @Test
    void aFileThatCannotBeWrittenLeavesTheConfigUntouchedAndSaysWhy() throws Exception {
        Path notADirectory = Files.writeString(tempDir.resolve("plain-file"), "x");
        AppServices stuck = AppServices.open(notADirectory.resolve("config.json")); // its parent is a file
        try {
            SettingsPresenter broken = new SettingsPresenter(stuck);
            String before = stuck.config().toJson();

            Result result = broken.apply(changed());

            assertThat(result.ok()).isFalse();
            assertThat(result.message()).startsWith("Could not save the settings:");
            assertThat(stuck.config().toJson()).isEqualTo(before);
        } finally {
            stuck.shutdown();
        }
    }
}
