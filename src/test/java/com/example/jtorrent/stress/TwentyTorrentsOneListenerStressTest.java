package com.example.jtorrent.stress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeLeecher;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Twenty torrents seeded through the one listening port: each connection reaches its own torrent and gets its data. */
class TwentyTorrentsOneListenerStressTest {

    private static final int PIECE = 16384;
    private static final int TORRENTS = 20;
    private static final int PIECES = 4;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(600)
    void everyLeecherGetsTheBytesOfTheTorrentItAskedForThroughASingleListenPort() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setSeedAfterComplete(true);
            config.setMaxActiveDownloads(0);
            config.setMaxActiveSeeds(0);
            config.setMaxActiveTorrents(0);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            TorrentSessionManager manager = new TorrentSessionManager(config);
            List<FakeLeecher> leechers = new ArrayList<>();
            try {
                List<TorrentFixture> fixtures = new ArrayList<>();
                for (int i = 0; i < TORRENTS; i++) {
                    Path dir = Files.createDirectories(tempDir.resolve("t" + i));
                    TorrentFixture fixture = TorrentFixture.create(dir, PIECES, PIECE, tracker.announceUrl(), 100 + i);
                    fixtures.add(fixture);
                    String hash = manager.addTorrent(fixture.torrentPath.toString(), dir.toString());
                    manager.startTorrent(hash);
                }
                for (TorrentFixture fixture : fixtures) {
                    String hash = fixture.torrent.infoHashHex();
                    await().atMost(Duration.ofSeconds(120)).until(() -> manager.getSession(hash).isComplete());
                }
                await().atMost(Duration.ofSeconds(30)).until(() -> manager.getListenPort() > 0);
                int port = manager.getListenPort();
                for (TorrentFixture fixture : fixtures) {
                    FakeLeecher leecher = new FakeLeecher(fixture.torrent.infoHash(), port);
                    leechers.add(leecher);
                    leecher.sendInterested();
                }
                for (int i = 0; i < TORRENTS; i++) {
                    FakeLeecher leecher = leechers.get(i);
                    await().atMost(Duration.ofSeconds(120)).until(leecher::isUnchoked);

                    leecher.request(i % PIECES, 0, PIECE);
                }
                for (FakeLeecher leecher : leechers) {
                    await().atMost(Duration.ofSeconds(120)).until(() -> leecher.bytesReceived() == PIECE);
                }
                for (int i = 0; i < TORRENTS; i++) {
                    assertThat(manager.getSession(fixtures.get(i).torrent.infoHashHex()).getTotalUploadedBytes())
                            .as("torrent %d uploaded only to its own leecher", i).isEqualTo(PIECE);
                }
            } finally {
                leechers.forEach(FakeLeecher::close);
                manager.shutdown();
            }
        }
    }
}
