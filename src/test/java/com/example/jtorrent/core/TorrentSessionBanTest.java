package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeLeecher;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Disconnecting and banning peers on a live session, against loopback fake peers. */
class TorrentSessionBanTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    /** A running session plus what it needs, closed by the test. */
    private final class Rig implements AutoCloseable {
        final FakeHttpTracker tracker;
        final TorrentFixture fixture;
        final Config config = new Config();
        final IPBanlistManager banlist;
        TorrentSession session;
        Thread runner;

        Rig() throws Exception {
            tracker = new FakeHttpTracker().withInterval(1800);
            fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            banlist = new IPBanlistManager(tempDir.resolve("banlist.txt"));
            config.setPort(TorrentFixture.freePort());
            config.setDhtEnabled(false);
            config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        }

        void start() {
            session = newSession();
            runner = new Thread(() -> {
                try {
                    session.start();
                } catch (Exception ignored) {
                    // stopped by the test
                }
            }, "session-runner");
            runner.setDaemon(true);
            runner.start();
        }

        TorrentSession newSession() {
            try {
                TorrentSession created = new TorrentSession(fixture.torrentPath.toUri(),
                        Files.createDirectories(tempDir.resolve("downloads")), config, Logger.getLogger("ban"),
                        new ManualPeriodic());
                created.setBanlist(banlist);
                return created;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void close() throws Exception {
            if (session != null && runner != null) {
                session.stop();
                runner.join(15_000);
            }
            tracker.close();
        }
    }

    @Test
    @Timeout(120)
    void disconnectClosesTheSocketAndReturnsTheOutstandingBlocksToThePool() throws Exception {
        try (Rig rig = new Rig();
                FakeSeeder seeder = new FakeSeeder(rig.fixture.torrent.infoHash(), rig.fixture.content, PIECE)
                        .stalling()) {
            rig.tracker.returningPeers(seeder.address());
            rig.start();
            InetSocketAddress peer = seeder.address();
            await().atMost(Duration.ofSeconds(60)).until(
                    () -> rig.session.requestTracker() != null && rig.session.requestTracker().getRequestCount(peer) > 0);
            int piece = rig.session.requestTracker().getAllRequests().get(0).getPieceIndex();
            int offset = rig.session.requestTracker().getAllRequests().get(0).getOffset();
            assertThat(rig.session.requestTracker().isRequested(piece, offset)).as("pending on that peer").isTrue();

            boolean disconnected = rig.session.disconnectPeer(peer);

            assertThat(disconnected).isTrue();
            assertThat(seeder.awaitDisconnect(10, TimeUnit.SECONDS)).as("the peer's socket was closed").isTrue();
            assertThat(rig.session.requestTracker().getRequestCount(peer)).as("nothing left on it").isZero();
            assertThat(rig.session.requestTracker().isRequested(piece, offset))
                    .as("the block can be requested from another peer").isFalse();
        }
    }

    @Test
    @Timeout(60)
    void disconnectingAnUnknownPeerReportsFalse() throws Exception {
        try (Rig rig = new Rig()) {
            rig.session = rig.newSession();

            assertThat(rig.session.disconnectPeer(new InetSocketAddress("127.0.0.1", 9))).isFalse();
        }
    }

    @Test
    @Timeout(120)
    void afterABanANewInboundConnectionFromThatIpIsRejectedAndTheOneThatWasOpenIsClosed() throws Exception {
        try (Rig rig = new Rig()) {
            rig.start();
            try (FakeLeecher before = connectWhenListening(rig, "127.0.0.2")) {
                // wait until the session has the inbound peer
                await().atMost(Duration.ofSeconds(30)).until(() -> !rig.session.getActivePeersSnapshot().isEmpty());

                int closed = rig.session.banPeer("127.0.0.2");

                assertThat(closed).as("one connection closed").isEqualTo(1);
                assertThat(before.awaitClosed(10, TimeUnit.SECONDS)).as("the open connection was closed").isTrue();
                assertThat(rig.banlist.isBanned("127.0.0.2")).isTrue();
                assertThatThrownBy(() -> new FakeLeecher(rig.fixture.torrent.infoHash(), rig.config.getPort(),
                        "127.0.0.2")).as("a new connection from that IP is refused").isInstanceOf(Exception.class);
                try (FakeLeecher other = new FakeLeecher(rig.fixture.torrent.infoHash(), rig.config.getPort())) {
                    assertThat(other).as("another IP is still welcome").isNotNull();
                }
            }
        }
    }

    /** The session opens its listener a moment after start(); keep trying until it accepts. */
    private static FakeLeecher connectWhenListening(Rig rig, String source) {
        FakeLeecher[] connected = new FakeLeecher[1];
        await().atMost(Duration.ofSeconds(30)).ignoreExceptions().until(() -> {
            connected[0] = new FakeLeecher(rig.fixture.torrent.infoHash(), rig.config.getPort(), source);
            return true;
        });
        return connected[0];
    }

    @Test
    @Timeout(120)
    void aBannedAddressReturnedByTheTrackerIsNeverDialled() throws Exception {
        try (Rig rig = new Rig();
                FakeSeeder banned = new FakeSeeder(rig.fixture.torrent.infoHash(), rig.fixture.content, PIECE,
                        "127.0.0.2");
                FakeSeeder good = new FakeSeeder(rig.fixture.torrent.infoHash(), rig.fixture.content, PIECE)
                        .stalling()) {
            rig.banlist.banIP("127.0.0.2");
            rig.tracker.returningPeers(banned.address(), good.address());

            rig.start();

            assertThat(good.awaitHandshake(60, TimeUnit.SECONDS)).as("the allowed peer is contacted").isTrue();
            await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(banned.remotePeerIds()).as("the banned peer is not").isEmpty());
        }
    }

    @Test
    @Timeout(60)
    void bannedAddressesAreDroppedFromDiscoveryResultsWhateverTheirSource() throws Exception {
        try (Rig rig = new Rig()) {
            rig.session = rig.newSession();
            rig.banlist.banIP("203.0.113.5");
            rig.banlist.banRange("198.51.100.0", "198.51.100.255");
            List<InetSocketAddress> results = List.of(
                    new InetSocketAddress("203.0.113.5", 6881),
                    new InetSocketAddress("203.0.113.6", 6881),
                    new InetSocketAddress("198.51.100.77", 51413),
                    new InetSocketAddress("192.0.2.1", 6881));

            Set<InetSocketAddress> kept = rig.session.withoutBanned(results);

            assertThat(kept).containsExactlyInAnyOrder(new InetSocketAddress("203.0.113.6", 6881),
                    new InetSocketAddress("192.0.2.1", 6881));
        }
    }

    @Test
    @Timeout(60)
    void theBanListIsSharedAcrossSessionsAndSurvivesAReload() throws Exception {
        try (Rig rig = new Rig()) {
            TorrentSession first = rig.newSession();
            first.banPeer("192.0.2.99");

            IPBanlistManager reloaded = new IPBanlistManager(tempDir.resolve("banlist.txt"));

            assertThat(reloaded.isBanned("192.0.2.99")).isTrue();
        }
    }
}
