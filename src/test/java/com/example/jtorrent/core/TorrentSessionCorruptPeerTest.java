package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A peer that keeps sending corrupt pieces is blamed, banned and disconnected; the download finishes from a good one. */
class TorrentSessionCorruptPeerTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void aPeerThatSentThreeCorruptPiecesIsBannedAndDisconnectedAndTheDownloadCompletesFromTheGoodSeeder()
            throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 8, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder bad = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE, "127.0.0.5")
                    .corrupting();
                    FakeSeeder good = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).gated()) {
                tracker.returningPeers(bad.address(), good.address());
                Config config = new Config();
                config.setPort(TorrentFixture.freePort());
                config.setDhtEnabled(false);
                config.setSeedAfterComplete(false);
                config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
                IPBanlistManager banlist = new IPBanlistManager(tempDir.resolve("banlist.txt"));
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                        Logger.getLogger("corrupt"), new ManualPeriodic());
                session.setBanlist(banlist);
                Thread runner = new Thread(() -> {
                    try {
                        session.start();
                    } catch (Exception ignored) {
                        // outcome asserted below
                    }
                }, "session-runner");
                runner.setDaemon(true);
                runner.start();

                await().atMost(Duration.ofSeconds(90)).until(() -> banlist.isBanned(InetAddress.getByName("127.0.0.5")));
                assertThat(session.getVerificationFailures()).isGreaterThanOrEqualTo(3);
                assertThat(banlist.isBanned(InetAddress.getByName("127.0.0.1"))).as("the good seeder").isFalse();
                assertThat(bad.awaitDisconnect(30, TimeUnit.SECONDS)).as("bad peer disconnected").isTrue();

                good.release();
                runner.join(120_000);

                assertThat(runner.isAlive()).isFalse();
                assertThat(session.isComplete()).isTrue();
                assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin")))
                        .isEqualTo(fixture.content);
            }
        }
    }
}
