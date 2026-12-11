package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class TorrentSessionManagerPauseResumeTest {

    @TempDir
    Path tempDir;

    @Test
    @Timeout(120)
    void pauseAllStopsEveryRunningTorrentAndResumeAllStartsThemAgain() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        TorrentSessionManager manager = new TorrentSessionManager(config);
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            String[] hashes = new String[2];
            for (int i = 0; i < 2; i++) {
                Path dir = Files.createDirectories(tempDir.resolve("src" + i));
                byte[] content = new byte[3 * 16384];
                new java.util.Random(i).nextBytes(content);
                Path data = Files.write(dir.resolve("data" + i + ".bin"), content);
                Path torrent = dir.resolve("t.torrent");
                new com.example.jtorrent.metadata.TorrentCreator.Builder().addTracker(tracker.announceUrl())
                        .setPieceSize(16384).build().createTorrent(data, torrent, null);
                hashes[i] = manager.addTorrent(torrent.toString(), tempDir.resolve("dl" + i).toString());
            }
            // one running, one never started
            manager.startTorrent(hashes[0]);
            await().atMost(Duration.ofSeconds(60)).until(() -> manager.getSession(hashes[0]).isRunning());

            assertThat(manager.pauseAll()).as("only the running torrent is paused").isEqualTo(1);
            await().atMost(Duration.ofSeconds(30)).until(() -> !manager.getSession(hashes[0]).isRunning());

            assertThat(manager.resumeAll()).as("both paused torrents are started").isEqualTo(2);
            await().atMost(Duration.ofSeconds(60)).until(() -> manager.getSession(hashes[0]).isRunning()
                    && manager.getSession(hashes[1]).isRunning());
            assertThat(manager.resumeAll()).as("nothing left to resume").isZero();

            assertThat(manager.pauseAll()).isEqualTo(2);
            await().atMost(Duration.ofSeconds(30)).until(() -> manager.getAllSessions().stream()
                    .noneMatch(TorrentSession::isRunning));
        } finally {
            manager.shutdown();
        }
    }
}
