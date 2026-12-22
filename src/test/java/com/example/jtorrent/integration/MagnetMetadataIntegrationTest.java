package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.parser.BencodeParser;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.persistence.DownloadList;
import com.example.jtorrent.web.JsonResponse;
import com.example.jtorrent.web.TorrentController;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A magnet link carries only the hash: the metadata comes from a peer (BEP 9) and then the content. */
class MagnetMetadataIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(120)
    void concurrentChoicesKeepTheirDestinationsAcrossMetadataAndRestart() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        config.setAutoStart(false);
        config.setSeedAfterComplete(false);
        config.setStateDirectory(Files.createDirectory(tempDir.resolve("state")).toString());
        Path first = tempDir.resolve("first default");
        Path second = tempDir.resolve("chosen");
        config.setDownloadDirectory(first.toString());
        Path list = tempDir.resolve("state/downloads.json");
        try (FakeHttpTracker one = new FakeHttpTracker(); FakeHttpTracker two = new FakeHttpTracker()) {
            TorrentFixture a = TorrentFixture.create(Files.createDirectory(tempDir.resolve("a")), 3, PIECE,
                    one.announceUrl());
            TorrentFixture b = TorrentFixture.create(Files.createDirectory(tempDir.resolve("b")), 5, PIECE,
                    two.announceUrl());
            String ha = a.torrent.infoHashHex().toLowerCase();
            String hb = b.torrent.infoHashHex().toLowerCase();
            try (FakeSeeder sa = new FakeSeeder(a.torrent.infoHash(), a.content, PIECE)
                         .withMetadata(BencodeParser.encode(a.torrent.infoMap()));
                 FakeSeeder sb = new FakeSeeder(b.torrent.infoHash(), b.content, PIECE)
                         .withMetadata(BencodeParser.encode(b.torrent.infoMap()))) {
                one.returningPeers(sa.address());
                two.returningPeers(sb.address());
                TorrentSessionManager manager = new TorrentSessionManager(config);
                manager.setDownloadList(new DownloadList(list));
                try {
                    TorrentController api = new TorrentController(manager);
                    addHeld(api, ha, one, "");
                    addHeld(api, hb, two, second.toString());
                    config.setDownloadDirectory(tempDir.resolve("changed").toString());
                    await().atMost(Duration.ofSeconds(35)).until(() -> manager.getSession(ha).isAwaitingFileSelection()
                            && manager.getSession(hb).isAwaitingFileSelection());
                    assertThat(manager.getSession(ha).getContentDirectory()).isEqualTo(first);
                    assertThat(manager.getSession(hb).getContentDirectory()).isEqualTo(second);
                } finally {
                    manager.shutdown();
                }
                TorrentSessionManager restored = new TorrentSessionManager(config);
                restored.setDownloadList(new DownloadList(list));
                try {
                    assertThat(restored.restoreDownloads()).isEqualTo(2);
                    restored.startTorrent(hb);
                    restored.startTorrent(ha);
                    await().atMost(Duration.ofSeconds(35)).until(() -> restored.getSession(ha).isAwaitingFileSelection()
                            && restored.getSession(hb).isAwaitingFileSelection());
                    restored.getSession(hb).confirmFileSelection();
                    restored.getSession(ha).confirmFileSelection();
                    await().atMost(Duration.ofSeconds(30)).until(() -> restored.getSession(ha).isComplete()
                            && restored.getSession(hb).isComplete());
                    assertThat(Files.readAllBytes(first.resolve("payload.bin"))).isEqualTo(a.content);
                    assertThat(Files.readAllBytes(second.resolve("payload.bin"))).isEqualTo(b.content);
                    assertThat(tempDir.resolve("changed/payload.bin")).doesNotExist();
                } finally {
                    restored.shutdown();
                }
            }
        }
    }

    private static void addHeld(TorrentController api, String hash, FakeHttpTracker tracker, String destination) {
        String magnet = "magnet:?xt=urn:btih:" + hash + "&tr="
                + URLEncoder.encode(tracker.announceUrl(), StandardCharsets.UTF_8);
        String reply = api.add(JsonResponse.toJson(java.util.Map.of("input", magnet, "chooseFiles", true,
                "outputDir", destination)));
        assertThat(JsonResponse.parse(reply)).containsEntry("success", true);
    }

    @Test
    @Timeout(180)
    void aMagnetLinkIsResolvedThroughTheMetadataExchangeAndTheContentDownloadedByteForByte() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 5, PIECE,
                    tracker.announceUrl());
            byte[] info = BencodeParser.encode(fixture.torrent.infoMap());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .withMetadata(info)) {
                tracker.returningPeers(seeder.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                TorrentSessionManager manager = new TorrentSessionManager(config);
                try {
                    String magnet = "magnet:?xt=urn:btih:" + fixture.torrent.infoHashHex().toLowerCase()
                            + "&dn=payload.bin&tr=" + URLEncoder.encode(tracker.announceUrl(), StandardCharsets.UTF_8);
                    String hash = manager.addTorrent(magnet, tempDir.resolve("dl").toString());
                    manager.startTorrent(hash);
                    await().atMost(Duration.ofSeconds(120)).until(() -> manager.getSession(hash).isComplete());

                    assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin")))
                            .isEqualTo(fixture.content);
                    assertThat(manager.getSession(hash).getTorrentFile().infoHash())
                            .isEqualTo(fixture.torrent.infoHash());
                    assertThat(tempDir.resolve("state").resolve(hash + ".info")).hasBinaryContent(info);
                } finally {
                    manager.shutdown();
                }
            }
        }
    }
}
