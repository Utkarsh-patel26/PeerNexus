package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.DhtSettings;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A seeding session announces itself in the DHT, so recipients (and other recipients) can find it there. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ShareDhtAnnounceTest {

    @TempDir
    Path tempDir;

    @Test
    void aSeedingSessionAnnouncesItsPortInTheDhtNowAndEveryHalfHour() throws Exception {
        DhtNode hub = new DhtNode(DhtSettings.loopback().random(new Random(31)).requestTimeoutMillis(1_500)
                .bootstrapBackoffMillis(10));
        DhtNode reader = new DhtNode(DhtSettings.loopback().random(new Random(32)).requestTimeoutMillis(1_500)
                .bootstrapBackoffMillis(10));
        try {
            InetSocketAddress hubAddress = new InetSocketAddress(InetAddress.getLoopbackAddress(), hub.getPort());
            reader.bootstrap(List.of(hubAddress));
            Path dl = Files.createDirectories(tempDir.resolve("dl"));
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, 16384,
                    "http://127.0.0.1:1/announce");
            Files.write(dl.resolve("payload.bin"), fixture.content);
            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtPort(TorrentFixture.freePort());
            config.setDhtEnabled(true);
            config.setDhtBootstrapNodes(List.of("127.0.0.1:" + hub.getPort()));
            config.setLsdEnabled(false);
            config.setSeedAfterComplete(true);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            ManualPeriodic periodic = new ManualPeriodic();
            TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), dl, config,
                    Logger.getLogger("dht-announce"), periodic);

            try (RunningSession running = new RunningSession(session)) {
                await().atMost(Duration.ofSeconds(60)).until(() -> reader.getPeers(fixture.torrent.infoHash())
                        .stream().anyMatch(p -> p.getPort() == config.getPort()));
                assertThat(periodic.periods()).contains(30 * 60 * 1000L);
            }
        } finally {
            reader.close();
            hub.close();
        }
    }
}
