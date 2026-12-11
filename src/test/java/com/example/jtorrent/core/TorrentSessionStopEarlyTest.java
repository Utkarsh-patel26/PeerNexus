package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.scheduler.BandwidthLimiter;
import com.example.jtorrent.scheduler.PeerConnectionManager;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Stopping a session whose metadata is still being fetched (a magnet link) must not throw. */
class TorrentSessionStopEarlyTest {

    @TempDir
    Path tempDir;

    @Test
    @Timeout(60)
    void stoppingAMagnetSessionBeforeItsMetadataArrivesDoesNotThrow() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        TorrentSession session = new TorrentSession(
                URI.create("magnet:?xt=urn:btih:" + "ab".repeat(20)), tempDir.resolve("dl"), config,
                Logger.getLogger("early"), new ManualPeriodic());
        session.useSharedLimits(new BandwidthLimiter(0, 0), new PeerConnectionManager());
        Thread runner = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // stopped while loading
            }
        }, "early-runner");
        runner.setDaemon(true);
        runner.start();
        await().atMost(Duration.ofSeconds(30)).until(session::isRunning);

        assertThatCode(session::stop).doesNotThrowAnyException();
        runner.join(15_000);
    }
}
