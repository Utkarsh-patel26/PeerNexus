package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.ActivePeer;
import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.PeerPathEvent;
import com.example.jtorrent.events.PieceCompletedEvent;
import com.example.jtorrent.holepunch.PunchServices;
import com.example.jtorrent.holepunch.RelayTags;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.net.PathKind;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayEndpoint;
import com.example.jtorrent.relay.RelayServer;
import com.example.jtorrent.share.Share;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.share.ShareOptions;
import com.example.jtorrent.share.ShareReceiver;
import com.example.jtorrent.share.SenderLocator;
import com.example.jtorrent.share.SenderPaths;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A recipient whose link names a relay and no address: the transfer starts through the relay, moves to a punched direct
 * connection while it runs, and falls back to the relay when the direct connection drops.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ConnectionLadderIntegrationTest {

    private static final long SIZE = 16L * 1024 * 1024;

    @TempDir
    Path tempDir;

    private RelayServer relay;
    private AppServices sender;
    private AppServices receiver;
    private Config receiverConfig;
    private NodeIdentity senderIdentity;
    private Path file;
    private ShareLink link;
    private final List<PathKind> paths = new CopyOnWriteArrayList<>();
    private final List<Integer> pieces = new CopyOnWriteArrayList<>();
    private java.util.function.Consumer<PeerPathEvent> pathListener;
    private java.util.function.Consumer<PieceCompletedEvent> pieceListener;

    private static int freePort() throws Exception {
        return com.example.jtorrent.support.FreePorts.next();
    }

    private Config config(String name, boolean withRelay) throws Exception {
        Config config = new Config();
        config.setStateDirectory(Files.createDirectories(tempDir.resolve(name + "-state")).toString());
        config.setDownloadDirectory(Files.createDirectories(tempDir.resolve(name + "-dl")).toString());
        config.setPort(freePort());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false); // the paths under test must be the only ones: no peers found on this machine's LAN
        config.setSeedAfterComplete(true);
        if (withRelay) {
            config.setRelays(List.of("tcp://127.0.0.1:" + relay.tcpPort()));
        }
        return config;
    }

    @BeforeEach
    void setUp() throws Exception {
        relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).webSocket(0, null, null)
                .ipRates(0, 0));
        relay.start();
        Config senderConfig = config("sender", true);
        senderConfig.setMaxUploadBytesPerSec(512L << 10); // long enough to switch paths while it runs
        sender = AppServices.create(new ConfigStore(tempDir.resolve("sender.json")), senderConfig);
        sender.usePunchAddresses(() -> List.of(InetAddress.getLoopbackAddress()));
        receiverConfig = config("receiver", false);
        receiver = AppServices.create(new ConfigStore(tempDir.resolve("receiver.json")), receiverConfig);
        receiver.usePunchAddresses(() -> List.of(InetAddress.getLoopbackAddress()));
        senderIdentity = new IdentityStore(Path.of(senderConfig.getStateDirectory())).loadOrCreate();
        file = tempDir.resolve("movie.bin");
        Random random = new Random(11);
        byte[] block = new byte[1 << 20];
        try (var out = Files.newOutputStream(file)) {
            for (long done = 0; done < SIZE; done += block.length) {
                random.nextBytes(block);
                out.write(block);
            }
        }
        Share share = sender.shares().createShare(file, ShareOptions.defaults(), null).result().get(60,
                TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(20)).until(() -> relay.registeredNodes() == 1);
        // the link names the relay (as the web socket address it is reached at) and no direct address at all
        link = ShareLink.forShare(share, senderIdentity, List.of(URI.create("http://127.0.0.1:" + relay.webSocketPort())),
                List.of());
        byte[] hash = link.infoHash();
        pathListener = event -> {
            if (java.util.Arrays.equals(event.getInfoHash(), hash)) {
                paths.add(event.getPath());
            }
        };
        pieceListener = event -> {
            if (java.util.Arrays.equals(event.getInfoHash(), hash) && event.isHashValid()) {
                pieces.add(event.getPieceIndex());
            }
        };
        EventBus.getInstance().subscribe(PeerPathEvent.class, pathListener);
        EventBus.getInstance().subscribe(PieceCompletedEvent.class, pieceListener);
    }

    @AfterEach
    void tearDown() {
        EventBus.getInstance().unsubscribe(PeerPathEvent.class, pathListener);
        EventBus.getInstance().unsubscribe(PieceCompletedEvent.class, pieceListener);
        receiver.shutdown();
        sender.shutdown();
        relay.close();
    }

    /** Paths where the punch waits until the test lets it go, so the transfer starts on the relay for certain. */
    private CountDownLatch gatePunch() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        NodeIdentity me = new IdentityStore(Path.of(receiverConfig.getStateDirectory())).loadOrCreate();
        List<RelayEndpoint> relays = ShareReceiver.relaysOf(link);
        SenderLocator locator = new SenderLocator(null, me, Duration.ofSeconds(15));
        receiver.sessions().setSenderPathsFactory(l -> new SenderPaths(l.nodeId(), new SenderPaths.Dialer() {
            @Override
            public SenderLocator.Found open(byte[] tag) throws java.io.IOException {
                return locator.open(l.nodeId(), relays, tag);
            }

            @Override
            public com.example.jtorrent.relay.RelaySession coordinate(com.example.jtorrent.relay.RelayClient client,
                    byte[] sender, byte[] tag, Duration timeout) throws java.io.IOException {
                assertThat(RelayTags.isPunch(tag)).isTrue();
                try {
                    gate.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException("interrupted");
                }
                return SenderPaths.Dialer.super.coordinate(client, sender, tag, timeout);
            }
        }, () -> {
            receiver.sessions().startListening();
            return PunchServices.create("auto", receiver.sessions()::udpPort, receiverConfig::getPort, relays,
                    () -> List.of(InetAddress.getLoopbackAddress()));
        }, Duration.ofSeconds(10), com.example.jtorrent.share.RetryBackoff.fixed(500)));
        return gate;
    }

    private TorrentSession receive() throws Exception {
        Path out = Files.createDirectories(tempDir.resolve("downloads"));
        String hash = new ShareReceiver(receiver.sessions()).receive(link.toPeerNexusUri(), out);
        return receiver.sessions().getSession(hash);
    }

    private void assertReceivedIntact(TorrentSession session) throws Exception {
        await().atMost(Duration.ofSeconds(240)).until(session::isComplete);
        assertThat(Files.mismatch(file, tempDir.resolve("downloads").resolve("movie.bin"))).isEqualTo(-1L);
    }

    @Test
    void aLinkWithOnlyARelayStartsTheTransferThroughTheRelayOverNoise() throws Exception {
        CountDownLatch gate = gatePunch(); // never released: the relay carries it all

        TorrentSession session = receive();

        assertReceivedIntact(session);
        assertThat(paths).as("the only path the sender was reached by").containsOnly(PathKind.RELAY);
        assertThat(session.noiseConnectionCount()).isPositive();
        assertThat(gate.getCount()).isEqualTo(1);
    }

    @Test
    void theTransferMovesFromTheRelayToAPunchedConnectionWhileItRunsWithoutDownloadingAnythingTwice() throws Exception {
        CountDownLatch gate = gatePunch();
        TorrentSession session = receive();
        await().atMost(Duration.ofSeconds(120)).until(() -> session.getTotalDownloadedBytes() > 1_500_000);
        long beforeSwitch = session.getTotalDownloadedBytes();
        assertThat(paths).containsExactly(PathKind.RELAY);

        gate.countDown();

        await().atMost(Duration.ofSeconds(120)).until(() -> paths.contains(PathKind.PUNCHED));
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(session.getActivePeersSnapshot())
                .as("the relay is let go once the direct path carries the transfer")
                .noneMatch(peer -> peer.isConnected() && peer.getConnection().pathKind() == PathKind.RELAY));
        assertThat(beforeSwitch).as("it was already downloading through the relay").isPositive();
        assertThat(beforeSwitch).as("and was not finished").isLessThan(SIZE);
        assertReceivedIntact(session);
        assertThat(paths.get(0)).isEqualTo(PathKind.RELAY);
        assertThat(paths.subList(paths.indexOf(PathKind.PUNCHED), paths.size()))
                .as("ordinary rediscovery must not reopen the relay during a healthy direct transfer")
                .doesNotContain(PathKind.RELAY);
        assertThat(pieces).as("every piece written exactly once").doesNotHaveDuplicates()
                .hasSize(session.getTorrentFile().pieceCount());
    }

    @Test
    void whenTheDirectConnectionDropsTheRelayTakesOverAndTheTransferCompletes() throws Exception {
        CountDownLatch gate = gatePunch();
        TorrentSession session = receive();
        await().atMost(Duration.ofSeconds(120)).until(() -> session.getTotalDownloadedBytes() > 1_000_000);
        gate.countDown();
        await().atMost(Duration.ofSeconds(120)).until(() -> paths.contains(PathKind.PUNCHED));
        int punchedAt = paths.indexOf(PathKind.PUNCHED);
        assertThat(session.isComplete()).isFalse();

        // the network changes under the direct connection: it is gone
        for (ActivePeer peer : session.getActivePeersSnapshot()) {
            if (peer.getConnection().pathKind() == PathKind.PUNCHED) {
                peer.getConnection().close();
            }
        }

        await().atMost(Duration.ofSeconds(120)).until(() -> paths.subList(punchedAt, paths.size())
                .contains(PathKind.RELAY));
        assertReceivedIntact(session);
        assertThat(pieces).doesNotHaveDuplicates();
    }
}
