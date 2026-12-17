package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.PeerPathEvent;
import com.example.jtorrent.holepunch.Candidate;
import com.example.jtorrent.holepunch.CandidateGatherer;
import com.example.jtorrent.holepunch.PunchService;
import com.example.jtorrent.holepunch.Reflexive;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.net.PathKind;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayServer;
import com.example.jtorrent.share.RetryBackoff;
import com.example.jtorrent.share.Share;
import com.example.jtorrent.share.ShareInfo;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.share.ShareOptions;
import com.example.jtorrent.share.ShareReceiver;
import com.example.jtorrent.share.SenderLocator;
import com.example.jtorrent.share.SenderPaths;
import com.example.jtorrent.support.FreePorts;
import com.example.jtorrent.support.nat.NatBox;
import com.example.jtorrent.support.nat.NatNetwork;
import com.example.jtorrent.support.nat.NetworkPositions.Position;
import com.example.jtorrent.support.nat.RelayUdpEmulation;
import com.example.jtorrent.utp.UdpPort;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.io.TempDir;

import static com.example.jtorrent.support.nat.NetworkPositions.carrierGrade;
import static com.example.jtorrent.support.nat.NetworkPositions.firewalled;
import static com.example.jtorrent.support.nat.NetworkPositions.home;

/**
 * Share, link, download, for a sender and a recipient on each kind of network the emulator knows: every download must
 * be byte-identical, and the path it ends on must be the one the NATs allow. The two computers sit in the emulated
 * network (their hole punches cross it, with the NAT behaviour of each type); the relay that coordinates and carries
 * the first bytes is a real one on this machine. The transfer starts on the relay (the link names no address), moves to
 * a punched connection when the two NATs allow one, and stays on the relay when they do not.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ShareConnectivityIntegrationTest {

    private static final int PORT = 6881;
    private static final long SIZE = 1024L * 1024; // 1 MB: the path is what is tested, and a block is asked for once per round trip over the simulated links

    @TempDir
    Path tempDir;

    static Stream<Arguments> networks() {
        Position fullA = home("full-cone", NatBox.Type.FULL_CONE, "198.51.100.10", "192.168.1.2");
        Position fullB = home("full-cone", NatBox.Type.FULL_CONE, "198.51.100.20", "192.168.1.2");
        Position addrA = home("address-restricted", NatBox.Type.ADDRESS_RESTRICTED, "198.51.100.10", "192.168.1.2");
        Position addrB = home("address-restricted", NatBox.Type.ADDRESS_RESTRICTED, "198.51.100.20", "192.168.1.2");
        Position portA = home("port-restricted", NatBox.Type.PORT_RESTRICTED, "198.51.100.10", "192.168.1.2");
        Position portB = home("port-restricted", NatBox.Type.PORT_RESTRICTED, "198.51.100.20", "192.168.1.2");
        Position symA = home("symmetric", NatBox.Type.SYMMETRIC, "198.51.100.10", "192.168.1.2");
        Position symB = home("symmetric", NatBox.Type.SYMMETRIC, "198.51.100.20", "192.168.1.2");
        Position cgnatConeA = carrierGrade("cgnat-cone", NatBox.Type.PORT_RESTRICTED, "198.51.100.10", "100.64.0.2",
                "192.168.1.2");
        Position cgnatConeB = carrierGrade("cgnat-cone", NatBox.Type.PORT_RESTRICTED, "198.51.100.20", "100.64.0.3",
                "192.168.1.2");
        Position cgnatSymA = carrierGrade("cgnat-symmetric", NatBox.Type.SYMMETRIC, "198.51.100.10", "100.64.0.2",
                "192.168.1.2");
        Position cgnatSymB = carrierGrade("cgnat-symmetric", NatBox.Type.SYMMETRIC, "198.51.100.20", "100.64.0.3",
                "192.168.1.2");
        return Stream.of(
                Arguments.of(fullA, fullB, PathKind.PUNCHED),
                Arguments.of(addrA, addrB, PathKind.PUNCHED),
                Arguments.of(portA, portB, PathKind.PUNCHED),
                Arguments.of(symA, fullB, PathKind.PUNCHED),
                Arguments.of(fullA, symB, PathKind.PUNCHED),
                Arguments.of(symA, portB, PathKind.RELAY),
                Arguments.of(symA, symB, PathKind.RELAY),
                Arguments.of(cgnatConeA, cgnatConeB, PathKind.PUNCHED),
                Arguments.of(cgnatSymA, cgnatSymB, PathKind.RELAY),
                Arguments.of(firewalled("v6-firewall", "2001:db8:a::10"), firewalled("v6-firewall", "2001:db8:b::10"),
                        PathKind.PUNCHED));
    }

    private PunchService service(NatNetwork.Node node, UdpPort port, InetSocketAddress relayUdp) {
        CandidateGatherer gatherer = new CandidateGatherer(() -> List.of(), () -> PORT,
                () -> Reflexive.discover(port, relayUdp, Duration.ofSeconds(3)), Optional::empty);
        java.util.concurrent.atomic.AtomicReference<List<Candidate>> cached = new java.util.concurrent.atomic.AtomicReference<>();
        PunchService service = new PunchService(() -> port, () -> 0, () -> {
            synchronized (cached) {
                if (cached.get() == null) {
                    cached.set(gatherer.gather());
                }
                return cached.get();
            }
        }, System::nanoTime, new Random(5), Duration.ofSeconds(8), node.dialer());
        port.utp().onAccept(service::offerInbound);
        return service;
    }

    private Config config(String name) throws Exception {
        Config config = new Config();
        config.setStateDirectory(Files.createDirectories(tempDir.resolve(name + "-state")).toString());
        config.setDownloadDirectory(Files.createDirectories(tempDir.resolve(name + "-dl")).toString());
        config.setPort(FreePorts.next());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false); // the paths under test must be the only ones
        config.setSeedAfterComplete(true);
        return config;
    }

    @ParameterizedTest(name = "{0} -> {1}: {2}")
    @MethodSource("networks")
    void aShareArrivesIntactOverThePathTheNatsAllow(Position sendersNetwork, Position recipientsNetwork,
            PathKind expected) throws Exception {
        AtomicInteger punchAttempts = new AtomicInteger();
        List<PathKind> paths = new CopyOnWriteArrayList<>();
        try (NatNetwork network = new NatNetwork(System::currentTimeMillis, new Random(11), null);
                RelayServer relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0)
                        .webSocket(0, null, null).ipRates(0, 0))) {
            relay.start();
            NatNetwork.Node relayNode = network.node("relay", "203.0.113.1");
            try (RelayUdpEmulation reflexive = new RelayUdpEmulation(relayNode.bindUdp(7700))) {
                InetSocketAddress relayUdp = new InetSocketAddress(InetAddress.getByName("203.0.113.1"), 7700);
                NatNetwork.Node senderNode = sendersNetwork.build().apply(network);
                NatNetwork.Node recipientNode = recipientsNetwork.build().apply(network);
                try (UdpPort senderUdp = UdpPort.over(senderNode.bindUdp(PORT));
                        UdpPort recipientUdp = UdpPort.over(recipientNode.bindUdp(PORT))) {
                    runCase(relay, relayUdp, senderNode, senderUdp, recipientNode, recipientUdp, expected,
                            punchAttempts, paths);
                }
            }
        }
    }

    private void runCase(RelayServer relay, InetSocketAddress relayUdp, NatNetwork.Node senderNode, UdpPort senderUdp,
            NatNetwork.Node recipientNode, UdpPort recipientUdp, PathKind expected, AtomicInteger punchAttempts,
            List<PathKind> paths) throws Exception {
        Config senderConfig = config("sender");
        senderConfig.setRelays(List.of("tcp://127.0.0.1:" + relay.tcpPort()));
        senderConfig.setMaxUploadBytesPerSec(256L << 10); // long enough for the punch to finish while it runs
        AppServices sender = AppServices.create(new ConfigStore(tempDir.resolve("sender.json")), senderConfig);
        sender.usePunchService(service(senderNode, senderUdp, relayUdp));
        Config recipientConfig = config("recipient");
        AppServices recipient = AppServices.create(new ConfigStore(tempDir.resolve("recipient.json")),
                recipientConfig);
        PunchService recipientPunch = service(recipientNode, recipientUdp, relayUdp);
        Consumer<PeerPathEvent> listener = null;
        try {
            NodeIdentity senderIdentity = new IdentityStore(Path.of(senderConfig.getStateDirectory())).loadOrCreate();
            Path file = tempDir.resolve("movie.bin");
            byte[] content = new byte[(int) SIZE];
            new Random(21).nextBytes(content);
            Files.write(file, content);
            Share share = sender.shares().createShare(file, ShareOptions.defaults(), null).result().get(60,
                    TimeUnit.SECONDS);
            await().atMost(Duration.ofSeconds(20)).until(() -> relay.registeredNodes() == 1);
            ShareLink link = ShareLink.forShare(share, senderIdentity,
                    List.of(URI.create("http://127.0.0.1:" + relay.webSocketPort())), List.of());
            byte[] hash = link.infoHash();
            listener = event -> {
                if (java.util.Arrays.equals(event.getInfoHash(), hash)) {
                    paths.add(event.getPath());
                }
            };
            EventBus.getInstance().subscribe(PeerPathEvent.class, listener);
            NodeIdentity me = new IdentityStore(Path.of(recipientConfig.getStateDirectory())).loadOrCreate();
            List<com.example.jtorrent.relay.RelayEndpoint> relays = ShareReceiver.relaysOf(link);
            SenderLocator locator = new SenderLocator(null, me, Duration.ofSeconds(15));
            recipient.sessions().setSenderPathsFactory(l -> new SenderPaths(l.nodeId(),
                    tag -> locator.open(l.nodeId(), relays, tag), () -> {
                        punchAttempts.incrementAndGet();
                        recipient.sessions().startListening();
                        return recipientPunch;
                    }, Duration.ofSeconds(10), RetryBackoff.fixed(500)));

            String received = new ShareReceiver(recipient.sessions()).receive(link.toPeerNexusUri(),
                    Path.of(recipientConfig.getDownloadDirectory()));

            if (expected == PathKind.PUNCHED) {
                await().atMost(Duration.ofSeconds(120)).until(() -> paths.contains(PathKind.PUNCHED));
                await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(
                        sender.shares().info(share.infoHash()).peers()).as("the sender sees it as punched too")
                                .extracting(ShareInfo.Peer::via).contains("punched"));
            }
            await().atMost(Duration.ofSeconds(240)).until(() -> recipient.sessions().getSession(received) != null
                    && recipient.sessions().getSession(received).isComplete());
            assertThat(Files.mismatch(file, Path.of(recipientConfig.getDownloadDirectory()).resolve("movie.bin")))
                    .as("the download is byte-identical").isEqualTo(-1L);
            assertThat(paths).as("the transfer starts on the relay").isNotEmpty().first().isEqualTo(PathKind.RELAY);
            if (expected == PathKind.PUNCHED) {
                assertThat(paths).as("the NATs allow a hole, so the transfer moves to it").contains(PathKind.PUNCHED);
            } else {
                assertThat(paths).as("the NATs allow no hole, so it stays on the relay").doesNotContain(PathKind.PUNCHED);
                assertThat(punchAttempts.get()).as("a direct connection was tried").isPositive();
            }
        } finally {
            if (listener != null) {
                EventBus.getInstance().unsubscribe(PeerPathEvent.class, listener);
            }
            recipient.shutdown();
            sender.shutdown();
            recipientPunch.close();
        }
    }
}
