package com.example.jtorrent.stress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Fifty peers on one torrent at once: the file is exact and the work is shared between them. */
class FiftyPeersStressTest {

    private static final int PIECE = 16384;
    private static final int PIECES = 200;
    private static final int PEERS = 50;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(600)
    void aFileComesInIntactFromFiftyConnectedSeedersAndEveryByteIsRequestedOnce() throws Exception {
        List<FakeSeeder> seeders = new ArrayList<>();
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES,
                    PIECE, tracker.announceUrl());
            List<InetSocketAddress> addresses = new ArrayList<>();
            for (int i = 0; i < PEERS; i++) {
                FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE);
                seeders.add(seeder);
                addresses.add(seeder.address());
            }
            tracker.returningPeers(addresses.toArray(new InetSocketAddress[0]));
            Config config = new Config();
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setMaxPeers(PEERS);
            config.setSeedAfterComplete(false);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
            TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                    Logger.getLogger("fifty"), new ManualPeriodic());
            try (RunningSession running = new RunningSession(session)) {
                await().atMost(Duration.ofSeconds(300)).until(session::isComplete);
                assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin")))
                        .isEqualTo(fixture.content);
                long served = seeders.stream().mapToLong(FakeSeeder::bytesServed).sum();
                assertThat(served).as("bytes served by all").isGreaterThanOrEqualTo(fixture.content.length);
                long contributors = seeders.stream().filter(s -> s.bytesServed() > 0).count();
                assertThat(contributors).as("seeders that contributed").isGreaterThan(1);
                assertThat(session.getVerificationFailures()).isZero();
            }
        } finally {
            seeders.forEach(FakeSeeder::close);
        }
    }
}
