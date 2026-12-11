package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class TorrentSessionMaxPeersTest {

    private static final int PIECE = 16384;
    private static final int PEERS = 10;
    private static final int MAX = 5;

    @TempDir
    Path tempDir;

    private Set<InetSocketAddress> connected(TorrentSession session) {
        return session.getActivePeersSnapshot().stream().map(ActivePeer::getAddress).collect(Collectors.toSet());
    }

    @Test
    @Timeout(120)
    void neverMoreThanMaxPeersAreConnectedAndAFreedSlotIsRefilledFromThePeersThatWereTurnedAway() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            Path source = Files.createDirectories(tempDir.resolve("src"));
            TorrentFixture fixture = TorrentFixture.create(source, 4, PIECE, tracker.announceUrl());
            List<FakeSeeder> seeders = new ArrayList<>();
            try {
                for (int i = 0; i < PEERS; i++) {
                    seeders.add(new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).stalling());
                }
                tracker.returningPeers(seeders.stream().map(FakeSeeder::address).toArray(InetSocketAddress[]::new));

                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setMaxPeers(MAX);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(),
                        Files.createDirectories(tempDir.resolve("downloads")), config,
                        Logger.getLogger("max-peers"), new ManualPeriodic());
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // stopped by the test
                    }
                }, "session-runner");
                runner.setDaemon(true);
                runner.start();

                Set<InetSocketAddress> everConnected = ConcurrentHashMap.newKeySet();
                try {
                    int[] highWater = {0};
                    await().atMost(Duration.ofSeconds(60)).until(() -> {
                        Set<InetSocketAddress> now = connected(session);
                        everConnected.addAll(now);
                        highWater[0] = Math.max(highWater[0], now.size());
                        return now.size() >= MAX;
                    });
                    // keep watching for a while: it must stay at the limit, never above
                    await().during(Duration.ofSeconds(4)).atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                        Set<InetSocketAddress> now = connected(session);
                        everConnected.addAll(now);
                        highWater[0] = Math.max(highWater[0], now.size());
                        assertThat(now).hasSize(MAX);
                    });
                    assertThat(highWater[0]).as("most peers connected at any moment").isEqualTo(MAX);

                    // free a slot: the seeder that was connected goes away
                    InetSocketAddress dropped = connected(session).iterator().next();
                    seeders.stream().filter(s -> s.address().equals(dropped)).findFirst().orElseThrow().close();

                    await().atMost(Duration.ofSeconds(60)).until(() -> {
                        Set<InetSocketAddress> now = connected(session);
                        everConnected.addAll(now);
                        assertThat(now.size()).as("connected after a drop").isLessThanOrEqualTo(MAX);
                        return now.size() == MAX && !now.contains(dropped);
                    });
                    assertThat(everConnected).as("a peer that had been turned away took the freed slot")
                            .hasSizeGreaterThan(MAX);
                } finally {
                    session.stop();
                    runner.join(15_000);
                }
            } finally {
                seeders.forEach(FakeSeeder::close);
            }
        }
    }
}
