package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.DhtSettings;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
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

/** The tracker knows nobody: the only way to the seeder is a peer announced in the DHT. */
class DhtOnlyIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void aPeerFoundOnlyThroughTheDhtSuppliesTheWholeFile() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                DhtNode hub = new DhtNode(DhtSettings.loopback().random(new Random(11)).requestTimeoutMillis(1_500)
                        .bootstrapBackoffMillis(10));
                DhtNode announcer = new DhtNode(DhtSettings.loopback().random(new Random(12))
                        .requestTimeoutMillis(1_500).bootstrapBackoffMillis(10));
                try {
                    InetSocketAddress hubAddress = new InetSocketAddress(InetAddress.getLoopbackAddress(),
                            hub.getPort());
                    assertThat(announcer.bootstrap(List.of(hubAddress))).isTrue();
                    announcer.announcePeer(fixture.torrent.infoHash(), seeder.address().getPort());
                    assertThat(tracker.announces()).as("the tracker has been asked nothing yet").isEmpty();

                    Config config = new Config();
                    config.setPort(TorrentFixture.freePort());
                    config.setDhtPort(TorrentFixture.freePort());
                    config.setDhtEnabled(true);
                    config.setDhtBootstrapNodes(List.of("127.0.0.1:" + hub.getPort()));
                    config.setSeedAfterComplete(false);
                    config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                    TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"),
                            config, Logger.getLogger("dht-only"), new ManualPeriodic());
                    try (RunningSession running = new RunningSession(session)) {
                        await().atMost(Duration.ofSeconds(120)).until(session::isComplete);
                        assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin")))
                                .isEqualTo(fixture.content);
                        assertThat(seeder.bytesServed()).isEqualTo(fixture.content.length);
                    }
                } finally {
                    announcer.close();
                    hub.close();
                }
            }
        }
    }
}
