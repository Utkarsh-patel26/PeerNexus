package com.example.jtorrent.cli.handlers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.cli.ArgsParser;
import com.example.jtorrent.cli.CliArgs;
import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** --max-upload / --max-download (KB/s) reach the limiter that the download session applies to its peers. */
class SpeedLimitFlagsTest {

    @TempDir
    Path tempDir;

    @Test
    void theFlagsAreStoredInTheConfigAsBytesPerSecond() {
        CliArgs args = ArgsParser.parse(new String[] {"--max-upload", "100", "--max-download", "250", "x.torrent"});
        Config config = new Config();

        DownloadSessionHandler.applyCommandLineOverrides(config, args);

        assertThat(config.getMaxUploadBytesPerSec()).isEqualTo(100 * 1024);
        assertThat(config.getMaxDownloadBytesPerSec()).isEqualTo(250 * 1024);
    }

    @Test
    void zeroMeansUnlimited() {
        CliArgs args = ArgsParser.parse(new String[] {"--max-upload", "0", "--max-download", "0", "x.torrent"});
        Config config = new Config();
        config.setMaxUploadBytesPerSec(5);

        DownloadSessionHandler.applyCommandLineOverrides(config, args);

        assertThat(config.getMaxUploadBytesPerSec()).isZero();
        assertThat(config.getMaxDownloadBytesPerSec()).isZero();
    }

    @Test
    @Timeout(60)
    void aSessionStartedWithTheFlagsAppliesThemToItsLimiter() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, 16384,
                    tracker.announceUrl());
            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            DownloadSessionHandler.applyCommandLineOverrides(config, ArgsParser.parse(
                    new String[] {"--max-upload", "30", "--max-download", "60", "x.torrent"}));
            TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(),
                    Files.createDirectories(tempDir.resolve("downloads")), config, Logger.getLogger("flags"));
            Thread runner = new Thread(() -> {
                try {
                    session.start();
                } catch (Exception ignored) {
                    // stopped by the test
                }
            }, "session-runner");
            runner.setDaemon(true);
            runner.start();
            try {
                await().atMost(Duration.ofSeconds(30)).until(() -> session.getBandwidthLimiter() != null);

                assertThat(session.getBandwidthLimiter().getGlobalUploadLimit()).isEqualTo(30 * 1024);
                assertThat(session.getBandwidthLimiter().getGlobalDownloadLimit()).isEqualTo(60 * 1024);
            } finally {
                session.stop();
                runner.join(15_000);
            }
        }
    }
}
