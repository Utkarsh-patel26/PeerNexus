package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakePexPeer;
import com.example.jtorrent.support.ManualPeriodic;
import com.example.jtorrent.support.TorrentFixture;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Peer exchange (BEP 11, ut_pex) between real sessions and with scripted peers. */
@Timeout(180)
class PexSessionTest {

    private static final int PIECE = 16384;
    private static final long CHOKE_ROUND_MILLIS = 10_000;
    private static final long PEX_ROUND_MILLIS = 60_000;

    @TempDir
    Path tempDir;

    private final List<TorrentSession> sessions = new ArrayList<>();
    private final List<AutoCloseable> closeables = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (TorrentSession session : sessions) {
            session.stop();
        }
        for (AutoCloseable closeable : closeables) {
            closeable.close();
        }
    }

    private <T extends AutoCloseable> T track(T closeable) {
        closeables.add(closeable);
        return closeable;
    }

    private Config config(boolean pex) throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setPexEnabled(pex);
        // one state folder for every node: they all have the same identity, so none of them takes another for a
        // PeerNexus node to be reconnected over Noise (which would reshuffle the connections this test counts)
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        return config;
    }

    private TorrentSession start(Path torrentPath, Config config, ManualPeriodic runner) {
        TorrentSession session = new TorrentSession(torrentPath.toUri(), tempDir.resolve("dl" + System.nanoTime()),
                config, Logger.getLogger("pex-" + config.getPort()), runner);
        sessions.add(session);
        Thread thread = new Thread(() -> {
            try {
                session.start();
            } catch (Exception ignored) {
                // stopped by the test
            }
        }, "pex-session");
        thread.setDaemon(true);
        thread.start();
        return session;
    }

    private TorrentFixture fixture(String name, FakeHttpTracker tracker) throws Exception {
        return TorrentFixture.create(Files.createDirectories(tempDir.resolve(name)), 4, PIECE, tracker.announceUrl());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> extensions(Map<String, Object> handshake) {
        return (Map<String, Object>) handshake.get("m");
    }

    @Test
    void anExtendedHandshakeAdvertisesUtPexAndOurListenPort() throws Exception {
        FakeHttpTracker tracker = track(new FakeHttpTracker().withInterval(1800));
        TorrentFixture fixture = fixture("a", tracker);
        FakePexPeer peer = track(new FakePexPeer(fixture.torrent.infoHash(), true));
        tracker.returningPeers(peer.address());
        Config config = config(true);

        start(fixture.torrentPath, config, new ManualPeriodic());

        await().atMost(Duration.ofSeconds(60)).until(() -> !peer.clientHandshakes().isEmpty());
        Map<String, Object> handshake = peer.clientHandshakes().get(0);
        assertThat(extensions(handshake)).containsKey("ut_pex");
        assertThat(((Long) extensions(handshake).get("ut_pex"))).isPositive();
        assertThat(handshake.get("p")).isEqualTo((long) config.getPort());
    }

    @Test
    void withPexSwitchedOffNothingIsAdvertisedOrSent() throws Exception {
        FakeHttpTracker tracker = track(new FakeHttpTracker().withInterval(1800));
        TorrentFixture fixture = fixture("a", tracker);
        FakePexPeer peer = track(new FakePexPeer(fixture.torrent.infoHash(), true));
        tracker.returningPeers(peer.address());
        ManualPeriodic runner = new ManualPeriodic();

        start(fixture.torrentPath, config(false), runner);

        await().atMost(Duration.ofSeconds(60)).until(() -> !peer.clientHandshakes().isEmpty());
        assertThat(extensions(peer.clientHandshakes().get(0))).doesNotContainKey("ut_pex");
        assertThat(runner.periods()).doesNotContain(PEX_ROUND_MILLIS);
    }

    @Test
    void aPrivateTorrentAdvertisesNoPexSendsNoneAndIgnoresWhatItReceives() throws Exception {
        FakeHttpTracker tracker = track(new FakeHttpTracker().withInterval(1800));
        Path dir = Files.createDirectories(tempDir.resolve("private"));
        byte[] content = new byte[4 * PIECE];
        new java.util.Random(1).nextBytes(content);
        Path data = Files.write(dir.resolve("secret.bin"), content);
        Path torrentPath = dir.resolve("secret.torrent");
        new TorrentCreator.Builder().addTracker(tracker.announceUrl()).setPieceSize(PIECE).setPrivate(true).build()
                .createTorrent(data, torrentPath, null);
        byte[] infoHash = com.example.jtorrent.parser.TorrentFile.parse(torrentPath.toFile()).infoHash();
        FakePexPeer peer = track(new FakePexPeer(infoHash, true));
        FakePexPeer other = track(new FakePexPeer(infoHash, true));
        tracker.returningPeers(peer.address());
        ManualPeriodic runner = new ManualPeriodic();

        TorrentSession session = start(torrentPath, config(true), runner);

        await().atMost(Duration.ofSeconds(60)).until(() -> !peer.clientHandshakes().isEmpty());
        assertThat(extensions(peer.clientHandshakes().get(0))).doesNotContainKey("ut_pex");
        peer.sendPex(List.of(other.address()), List.of());
        for (int i = 0; i < 5; i++) {
            runner.fire();
        }
        await().during(Duration.ofSeconds(4)).atMost(Duration.ofSeconds(20))
                .until(() -> peer.receivedPex().isEmpty() && other.accepted() == 0);
        await().atMost(Duration.ofSeconds(30)).until(() -> session.getConnectedPeerCount() == 1);
    }

    @Test
    void peersAreAnnouncedToOthersEveryRoundOnlyWhenSomethingChangedAndDroppedPeersAreReported() throws Exception {
        FakeHttpTracker tracker = track(new FakeHttpTracker().withInterval(1800));
        TorrentFixture fixture = fixture("a", tracker);
        FakePexPeer first = track(new FakePexPeer(fixture.torrent.infoHash(), true));
        FakePexPeer second = track(new FakePexPeer(fixture.torrent.infoHash(), true));
        tracker.returningPeers(first.address(), second.address());
        ManualPeriodic runner = new ManualPeriodic();

        TorrentSession session = start(fixture.torrentPath, config(true), runner);
        await().atMost(Duration.ofSeconds(90)).until(() -> session.getActivePeersSnapshot().size() == 2
                && !first.clientHandshakes().isEmpty() && !second.clientHandshakes().isEmpty());
        assertThat(runner.periods()).as("one round per minute").contains(PEX_ROUND_MILLIS);

        runner.fire();
        await().atMost(Duration.ofSeconds(20)).until(() -> !first.receivedPex().isEmpty()
                && !second.receivedPex().isEmpty());
        assertThat(first.receivedPex().get(0).added()).containsExactly(second.address());
        assertThat(second.receivedPex().get(0).added()).containsExactly(first.address());
        assertThat(first.receivedPex().get(0).dropped()).isEmpty();

        runner.fire();
        runner.fire();
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10))
                .until(() -> first.receivedPex().size() == 1);

        second.disconnectClients();
        await().atMost(Duration.ofSeconds(30)).until(() -> session.getActivePeersSnapshot().size() == 1);
        runner.fire();
        await().atMost(Duration.ofSeconds(20)).until(() -> first.receivedPex().size() == 2);
        assertThat(first.receivedPex().get(1).added()).isEmpty();
        assertThat(first.receivedPex().get(1).dropped()).containsExactly(second.address());
    }

    @Test
    void peersLearnedThroughPexAreDialledUnlessBanned() throws Exception {
        FakeHttpTracker tracker = track(new FakeHttpTracker().withInterval(1800));
        TorrentFixture fixture = fixture("a", tracker);
        FakePexPeer source = track(new FakePexPeer(fixture.torrent.infoHash(), true));
        FakePexPeer wanted = track(new FakePexPeer(fixture.torrent.infoHash(), false));
        tracker.returningPeers(source.address());
        AtomicInteger bannedAttempts = new AtomicInteger();
        ServerSocket bannedHost = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.9"));
        track(bannedHost);
        Thread watcher = new Thread(() -> {
            try {
                while (true) {
                    bannedHost.accept().close();
                    bannedAttempts.incrementAndGet();
                }
            } catch (Exception e) {
                // closed
            }
        }, "banned-host-watcher");
        watcher.setDaemon(true);
        watcher.start();
        Config config = config(true);
        TorrentSession session = start(fixture.torrentPath, config, new ManualPeriodic());
        session.banPeer("127.0.0.9");
        await().atMost(Duration.ofSeconds(60)).until(() -> !source.clientHandshakes().isEmpty());

        source.sendPex(List.of(new InetSocketAddress("127.0.0.9", bannedHost.getLocalPort()), wanted.address()),
                List.of());

        await().atMost(Duration.ofSeconds(60)).until(() -> wanted.accepted() > 0);
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10)).until(() -> bannedAttempts.get() == 0);
        assertThat(wanted.accepted()).as("dialled once").isEqualTo(1);
    }

    @Test
    void anAddressInAPexMessageThatIsOurOwnListenerIsNotDialled() throws Exception {
        FakeHttpTracker tracker = track(new FakeHttpTracker().withInterval(1800));
        TorrentFixture fixture = fixture("a", tracker);
        FakePexPeer source = track(new FakePexPeer(fixture.torrent.infoHash(), true));
        tracker.returningPeers(source.address());
        Config config = config(true);
        TorrentSession session = start(fixture.torrentPath, config, new ManualPeriodic());
        await().atMost(Duration.ofSeconds(60)).until(() -> !source.clientHandshakes().isEmpty());

        source.sendPex(List.of(new InetSocketAddress("127.0.0.1", config.getPort())), List.of());

        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(10))
                .until(() -> session.getConnectedPeerCount() == 1);
    }

    @Test
    void aSessionLearnsOfAPeerOnlyItsNeighbourKnowsAndConnectsToIt() throws Exception {
        FakeHttpTracker trackerA = track(new FakeHttpTracker().withInterval(1800));
        FakeHttpTracker trackerB = track(new FakeHttpTracker().withInterval(1800));
        FakeHttpTracker trackerC = track(new FakeHttpTracker().withInterval(1800));
        TorrentFixture a = fixture("a", trackerA);
        TorrentFixture b = fixture("b", trackerB);
        TorrentFixture c = fixture("c", trackerC);
        assertThat(a.torrent.infoHash()).as("same torrent, different trackers").isEqualTo(c.torrent.infoHash());
        Config configA = config(true);
        Config configB = config(true);
        Config configC = config(true);
        InetSocketAddress addressB = new InetSocketAddress("127.0.0.1", configB.getPort());
        InetSocketAddress addressC = new InetSocketAddress("127.0.0.1", configC.getPort());
        trackerA.returningPeers(addressB);
        trackerB.returningPeers(addressC);
        // a tracker answer that is never empty keeps the session waiting for peers; nothing listens there
        trackerC.returningPeers(new InetSocketAddress("127.0.0.1", TorrentFixture.freePort()));
        ManualPeriodic runnerA = new ManualPeriodic();
        ManualPeriodic runnerB = new ManualPeriodic();
        ManualPeriodic runnerC = new ManualPeriodic();

        TorrentSession sessionC = start(c.torrentPath, configC, runnerC);
        await().atMost(Duration.ofSeconds(60)).until(() -> sessionC.isAcceptingPeers());
        TorrentSession sessionB = start(b.torrentPath, configB, runnerB);
        await().atMost(Duration.ofSeconds(60)).until(() -> sessionB.isAcceptingPeers());
        // C unchokes B once B is interested (a choke round), so B counts C among the peers it can tell about
        await().atMost(Duration.ofSeconds(90)).until(() -> {
            runnerC.fire(CHOKE_ROUND_MILLIS);
            return sessionB.getActivePeersSnapshot().stream().anyMatch(p -> p.getAddress().equals(addressC));
        });
        TorrentSession sessionA = start(a.torrentPath, configA, runnerA);
        // Drive B's unchoke rounds while A is connecting. Hold B's peer-exchange round until the initial topology is observed.
        await().atMost(Duration.ofSeconds(90)).until(() -> {
            if (sessionA.getActivePeersSnapshot().stream().anyMatch(p -> p.getAddress().equals(addressB))) {
                return true;
            }
            runnerB.fire(CHOKE_ROUND_MILLIS);
            return false;
        });
        assertThat(sessionA.getActivePeersSnapshot()).extracting(p -> p.getAddress())
                .as("A knows only B so far").containsExactly(addressB);

        await().atMost(Duration.ofSeconds(120)).until(() -> {
            runnerB.fire(PEX_ROUND_MILLIS);
            runnerC.fire(CHOKE_ROUND_MILLIS);
            return sessionA.getActivePeersSnapshot().stream().anyMatch(p -> p.getAddress().equals(addressC));
        });

        assertThat(sessionA.getActivePeersSnapshot()).extracting(p -> p.getAddress())
                .containsExactlyInAnyOrder(addressB, addressC);
    }
}
