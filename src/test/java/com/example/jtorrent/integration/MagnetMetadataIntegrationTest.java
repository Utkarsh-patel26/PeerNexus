package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.parser.BencodeParser;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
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
                } finally {
                    manager.shutdown();
                }
            }
        }
    }
}
