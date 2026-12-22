package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.persistence.DownloadList;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.share.ShareReceiver;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What was added comes back after a restart, as it was added. */
@Timeout(120)
class TorrentSessionManagerRestoreTest {

    @TempDir
    Path tempDir;

    private TorrentSessionManager first;
    private TorrentSessionManager second;

    private Config config() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setAutoStart(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    private TorrentSessionManager manager() throws Exception {
        TorrentSessionManager manager = new TorrentSessionManager(config());
        manager.setDownloadList(new DownloadList(tempDir.resolve("state").resolve("downloads.json")));
        return manager;
    }

    @AfterEach
    void tearDown() {
        if (first != null) {
            first.shutdown();
        }
        if (second != null) {
            second.shutdown();
        }
    }

    @Test
    void aTorrentFileAddedBeforeTheRestartIsInTheListAfterIt() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        first = manager();
        String hash = first.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out").toString());
        first.shutdown();

        second = manager();
        int restored = second.restoreDownloads();

        assertThat(restored).isEqualTo(1);
        assertThat(second.getSession(hash)).isNotNull();
    }

    @Test
    void explicitPauseSurvivesAutoStartOnTheNextLaunch() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        first = manager();
        String hash = first.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out").toString());
        first.stopTorrent(hash);
        first.shutdown();

        second = manager();
        second.getConfig().setAutoStart(true);
        assertThat(second.restoreDownloads()).isOne();
        assertThat(second.getSession(hash).isRunning()).isFalse();
        assertThat(new DownloadList(tempDir.resolve("state/downloads.json")).load().get(hash).paused()).isTrue();
    }

    @Test
    void aRemovedTorrentDoesNotComeBack() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        first = manager();
        String hash = first.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out").toString());
        first.removeTorrent(hash);
        first.shutdown();

        second = manager();

        assertThat(second.restoreDownloads()).isZero();
        assertThat(second.getAllSessions()).isEmpty();
    }

    @Test
    void aLinkComesBackWithItsSenderAndWaitsAgainForTheChoiceOfFiles() throws Exception {
        String link = ShareLink.of(new byte[20], new byte[32], List.<URI>of(), List.of("127.0.0.1:4242"), "movie.mp4",
                1000, null).toPeerNexusUri();
        first = manager();
        String hash = new ShareReceiver(first).add(link, tempDir.resolve("out"), true);
        first.shutdown();

        second = manager();
        second.restoreDownloads();

        TorrentSession session = second.getSession(hash);
        assertThat(session).isNotNull();
        assertThat(session.getInitialPeers()).containsExactly(new InetSocketAddress("127.0.0.1", 4242));
        assertThat(session.isFallbackTrackersEnabled()).as("a link never uses public trackers").isFalse();
    }

    @Test
    void aTorrentFileThatIsGoneIsDroppedFromTheListNotRetriedForever() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        first = manager();
        first.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out").toString());
        first.shutdown();
        Files.delete(fixture.torrentPath);

        second = manager();

        assertThat(second.restoreDownloads()).isZero();
        assertThat(new DownloadList(tempDir.resolve("state").resolve("downloads.json")).load()).isEmpty();
    }

    @Test
    void bareMagnetLearningPrivateMetadataStopsBeforePayloadAndStaysRestrictedOnRestore() throws Exception {
        byte[] content = new byte[16384];
        Path source = Files.write(tempDir.resolve("private.bin"), content);
        Path torrent = tempDir.resolve("private.torrent");
        new com.example.jtorrent.metadata.TorrentCreator.Builder().setPieceSize(16384).setPrivate(true)
                .addTracker("http://127.0.0.1:1/announce").build().createTorrent(source, torrent, null);
        var parsed = com.example.jtorrent.parser.TorrentFile.parse(torrent.toFile());
        try (var seeder = new com.example.jtorrent.support.FakeSeeder(parsed.infoHash(), content, 16384)
                .withMetadata(com.example.jtorrent.parser.BencodeParser.encode(parsed.infoMap()))) {
            first = manager();
            first.getConfig().setLsdEnabled(false);
            String hash = first.addTorrent("magnet:?xt=urn:btih:" + parsed.infoHashHex(),
                    tempDir.resolve("output").toString());
            TorrentSession session = first.getSession(hash);
            session.setFallbackTrackersEnabled(false);
            assertThat(session.allowsPublicDiscovery()).isTrue();
            session.addLocalPeer(seeder.address());
            first.startTorrent(hash);
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20))
                    .until(() -> session.getMetadataError() != null && !session.isRunning());
            assertThat(session.getMetadataError()).contains("Private torrent", ".torrent");
            assertThat(session.getLocalPeers()).isEmpty();
            assertThat(session.allowsPublicDiscovery()).isFalse();
            assertThat(seeder.requestedBlocks()).isEmpty();
            first.stopTorrent(hash);
            first.shutdown();

            second = manager();
            second.getConfig().setLsdEnabled(false);
            assertThat(second.restoreDownloads()).isOne();
            TorrentSession restored = second.getSession(hash);
            assertThat(restored.allowsPublicDiscovery()).isFalse();
            assertThat(restored.metadataTrackers(restored.magnet())).isEmpty();
            restored.addLocalPeer(seeder.address());
            assertThat(restored.getLocalPeers()).isEmpty();
            second.startTorrent(hash);
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10))
                    .until(() -> restored.getMetadataError() != null && !restored.isRunning());
            assertThat(restored.getMetadataError()).contains("Private torrent");
            assertThat(seeder.requestedBlocks()).isEmpty();
            assertThat(tempDir.resolve("output/private.bin")).doesNotExist();
        }
    }

    @Test
    void withoutAListNothingIsWrittenAnywhere() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                "http://127.0.0.1:1/announce");
        first = new TorrentSessionManager(config());

        first.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out").toString());

        assertThat(tempDir.resolve("state").resolve("downloads.json")).doesNotExist();
    }
}
