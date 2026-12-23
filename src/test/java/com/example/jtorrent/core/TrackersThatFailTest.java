package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Trackers only help to find peers: a download goes on when none answers, and each one's state is told as it is. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TrackersThatFailTest {

    private static final int PIECE = 32_768;

    @TempDir
    Path tempDir;

    private static String deadTracker() throws Exception {
        return "http://127.0.0.1:" + TorrentFixture.freePort() + "/announce"; // nothing listens there
    }

    private TorrentSession download(List<String> trackers, TorrentFixture fixture, List<InetSocketAddress> known)
            throws Exception {
        Path torrent = tempDir.resolve("tested.torrent");
        new TorrentCreator.Builder().addTrackers(trackers).setPieceSize(PIECE).build()
                .createTorrent(tempDir.resolve("payload.bin"), torrent, null);
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        config.setSeedAfterComplete(true);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        TorrentSession session = new TorrentSession(torrent.toUri(), tempDir.resolve("downloads"), config,
                Logger.getLogger("trackers"), new ManualPeriodic());
        session.setInitialPeers(known);
        Thread.ofPlatform().daemon().name("trackers-runner").start(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // the outcome is asserted through the files and the states
            }
        });
        return session;
    }

    private static TrackerStatus.State state(TorrentSession session, String url) {
        return session.getTrackerStatuses().stream().filter(status -> status.url().equals(url))
                .findFirst().orElseThrow().state();
    }

    @Test
    void aDownloadFinishesFromAKnownPeerWhileEveryTrackerFails() throws Exception {
        List<String> dead = List.of(deadTracker(), deadTracker());
        TorrentFixture fixture = TorrentFixture.create(tempDir, 8, PIECE, dead.get(0));
        try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
            TorrentSession session = download(dead, fixture, List.of(seeder.address()));
            try {
                await().atMost(Duration.ofSeconds(40)).until(session::isComplete);
                await().atMost(Duration.ofSeconds(15)).until(() -> dead.stream()
                        .allMatch(url -> state(session, url) == TrackerStatus.State.FAILED));
                assertThat(Files.readAllBytes(tempDir.resolve("downloads/payload.bin"))).isEqualTo(fixture.content);
            } finally {
                session.stop();
            }
        }
    }

    @Test
    void oneTrackerThatWorksIsEnoughAndTheOthersAreShownAsFailed() throws Exception {
        try (FakeHttpTracker working = new FakeHttpTracker().withInterval(1800)) {
            String dead = deadTracker();
            List<String> trackers = List.of(dead, working.announceUrl());
            TorrentFixture fixture = TorrentFixture.create(tempDir, 8, PIECE, dead);
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                working.returningPeers(seeder.address());
                TorrentSession session = download(trackers, fixture, List.of());
                try {
                    await().atMost(Duration.ofSeconds(40)).until(session::isComplete);
                    await().atMost(Duration.ofSeconds(15)).until(() -> state(session, dead) == TrackerStatus.State.FAILED);
                    assertThat(state(session, working.announceUrl())).isEqualTo(TrackerStatus.State.OK);
                } finally {
                    session.stop();
                }
            }
        }
    }
}
