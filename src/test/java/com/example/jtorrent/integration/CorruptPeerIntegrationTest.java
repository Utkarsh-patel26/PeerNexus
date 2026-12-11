package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.IPBanlistManager;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.RunningSession;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A peer that sends damaged data is blamed, banned (and the ban survives a restart of the list) and disconnected. */
class CorruptPeerIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void theCorruptPeerIsBannedAndTheFileStillArrivesIntactFromTheGoodOne() throws Exception {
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
                Path banFile = tempDir.resolve("banlist.txt");
                IPBanlistManager banlist = new IPBanlistManager(banFile);
                TorrentSession session = new TorrentSession(fixture.torrentPath.toUri(), tempDir.resolve("dl"), config,
                        Logger.getLogger("blame"), new ManualPeriodic());
                session.setBanlist(banlist);
                try (RunningSession running = new RunningSession(session)) {
                    await().atMost(Duration.ofSeconds(90))
                            .until(() -> banlist.isBanned(InetAddress.getByName("127.0.0.5")));
                    assertThat(session.getVerificationFailures()).isGreaterThanOrEqualTo(3);
                    assertThat(bad.awaitDisconnect(30, TimeUnit.SECONDS)).as("corrupt peer disconnected").isTrue();
                    assertThat(banlist.isBanned(InetAddress.getByName("127.0.0.1"))).as("good peer").isFalse();

                    good.release();
                    await().atMost(Duration.ofSeconds(120)).until(session::isComplete);
                    assertThat(Files.readAllBytes(tempDir.resolve("dl").resolve("payload.bin")))
                            .isEqualTo(fixture.content);
                }
                assertThat(new IPBanlistManager(banFile).isBanned(InetAddress.getByName("127.0.0.5")))
                        .as("the ban is still there after the list is loaded again").isTrue();
            }
        }
    }
}
