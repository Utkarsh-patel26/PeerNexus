package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** One limiter and one connection budget are shared by every torrent the application runs. */
@Timeout(60)
class TorrentSessionManagerLimitsTest {

    @TempDir
    Path tempDir;

    private Config config() throws Exception {
        Config config = new Config();
        config.setDhtEnabled(false);
        config.setPort(TorrentFixture.freePort());
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        config.setMaxUploadBytesPerSec(50 * 1024);
        config.setMaxDownloadBytesPerSec(200 * 1024);
        return config;
    }

    private String add(TorrentSessionManager manager, int seed) throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("src" + seed));
        TorrentFixture fixture = TorrentFixture.create(dir, 2 + seed, 16384, "http://127.0.0.1:9/announce");
        return manager.addTorrent(fixture.torrentPath.toString(), tempDir.resolve("out" + seed).toString());
    }

    @Test
    void theConfiguredCapsStartOffInTheSharedLimiterAndAllSessionsUseThatSameInstance() throws Exception {
        TorrentSessionManager manager = new TorrentSessionManager(config());
        try {
            String a = add(manager, 1);
            String b = add(manager, 2);

            assertThat(manager.getBandwidthLimiter().getGlobalUploadLimit()).isEqualTo(50 * 1024);
            assertThat(manager.getBandwidthLimiter().getGlobalDownloadLimit()).isEqualTo(200 * 1024);
            assertThat(manager.getSession(a).getBandwidthLimiter()).isSameAs(manager.getBandwidthLimiter());
            assertThat(manager.getSession(b).getBandwidthLimiter()).isSameAs(manager.getBandwidthLimiter());
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void changingTheLimitsAtRuntimeReachesEveryTorrentAndTheConfig() throws Exception {
        Config config = config();
        TorrentSessionManager manager = new TorrentSessionManager(config);
        try {
            String a = add(manager, 1);

            manager.setSpeedLimits(10 * 1024, 0);

            assertThat(manager.getSession(a).getBandwidthLimiter().getGlobalUploadLimit()).isEqualTo(10 * 1024);
            assertThat(manager.getSession(a).getBandwidthLimiter().getGlobalDownloadLimit()).as("0 = unlimited")
                    .isZero();
            assertThat(config.getMaxUploadBytesPerSec()).as("kept so a restart uses it").isEqualTo(10 * 1024);
            assertThat(config.getMaxDownloadBytesPerSec()).isZero();
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void aTorrentCanBeCappedOnItsOwn() throws Exception {
        TorrentSessionManager manager = new TorrentSessionManager(config());
        try {
            String a = add(manager, 1);

            manager.setTorrentSpeedLimits(a, 5 * 1024, 7 * 1024);

            assertThat(manager.getBandwidthLimiter().requestDownload(a, 1_000_000)).isLessThanOrEqualTo(7 * 1024);
            assertThat(manager.getBandwidthLimiter().requestUpload(a, 1_000_000)).isLessThanOrEqualTo(5 * 1024);
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void theSharedConnectionManagerUsesTheConfiguredGlobalLimit() throws Exception {
        Config config = config();
        config.setMaxGlobalPeers(7);
        TorrentSessionManager manager = new TorrentSessionManager(config);
        try {
            for (int i = 0; i < 7; i++) {
                assertThat(manager.getConnectionManager().beginConnect("x")).isTrue();
            }
            assertThat(manager.getConnectionManager().beginConnect("x")).isFalse();
        } finally {
            manager.shutdown();
        }
    }
}
