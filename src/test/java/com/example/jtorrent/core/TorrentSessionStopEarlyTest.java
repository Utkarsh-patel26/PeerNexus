package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.dht.MagnetLink;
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
    void anExplicitTrackerListIsNeverAugmentedWithPublicFallbacks() throws Exception {
        URI uri = URI.create("magnet:?xt=urn:btih:" + "ab".repeat(20));
        TorrentSession session = new TorrentSession(uri, tempDir, new Config(),
                Logger.getLogger("sources"), new ManualPeriodic());
        MagnetLink named = MagnetLink.parse(uri + "&tr=http%3A%2F%2F127.0.0.1%3A9000%2Fannounce");
        MagnetLink bare = MagnetLink.parse(uri.toString());
        TorrentSession restricted = new TorrentSession(URI.create(uri + "&tr=http%3A%2F%2F127.0.0.1%3A9000"),
                tempDir, new Config(), Logger.getLogger("restricted"), new ManualPeriodic());
        assertThat(restricted.allowsPublicDiscovery()).isFalse();
        restricted.addLocalPeer(new java.net.InetSocketAddress("127.0.0.1", 9001));
        assertThat(restricted.getLocalPeers()).isEmpty();
        assertThat(session.allowsPublicDiscovery()).isTrue();
        assertThat(session.metadataTrackers(named)).containsExactly("http://127.0.0.1:9000/announce");
        assertThat(session.metadataTrackers(bare)).isNotEmpty();
        session.setFallbackTrackersEnabled(false);
        assertThat(session.metadataTrackers(bare)).isEmpty();
        assertThat(session.metadataTrackers(named)).hasSize(1);
        session.setPrivateShare(true);
        assertThat(session.allowsPublicDiscovery()).isFalse();
        assertThat(session.metadataTrackers(named)).isEmpty();
    }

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
        session.setFallbackTrackersEnabled(false);
        session.setMetadataRetries(2, 30_000);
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
        assertThat(runner.isAlive()).isFalse();
    }
}
