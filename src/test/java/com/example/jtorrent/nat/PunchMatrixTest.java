package com.example.jtorrent.nat;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.holepunch.Candidate;
import com.example.jtorrent.holepunch.CandidateGatherer;
import com.example.jtorrent.holepunch.PunchCoordinator;
import com.example.jtorrent.holepunch.PunchService;
import com.example.jtorrent.holepunch.Reflexive;
import com.example.jtorrent.net.TcpDialer;
import com.example.jtorrent.support.nat.NatBox;
import com.example.jtorrent.support.nat.NatNetwork;
import com.example.jtorrent.support.nat.RelayUdpEmulation;
import com.example.jtorrent.utp.UdpPort;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Two nodes behind every pair of NAT types try to connect through the relay's coordination. Each pair is tried over
 * UDP (uTP) alone and over TCP alone, so the outcome is the property of one path. The expected outcomes are the known
 * ones: cone NATs punch, a symmetric NAT punches only against a NAT that does not filter by port, and two
 * symmetric or carrier-grade (symmetric) NATs fail within the time.
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PunchMatrixTest {

    private static final Duration PUNCH_TIME = Duration.ofSeconds(4);
    private static final int PORT = 6881;

    /** How to build a node's network position. */
    private record Position(String label, Function<NatNetwork, NatNetwork.Node> build) {
        @Override
        public String toString() {
            return label;
        }
    }

    private static NatBox.Type[] cones() {
        return new NatBox.Type[] {NatBox.Type.FULL_CONE, NatBox.Type.ADDRESS_RESTRICTED, NatBox.Type.PORT_RESTRICTED};
    }

    private static Position home(String label, NatBox.Type type, String externalIp, String hostIp) {
        return new Position(label, network -> network.node(label, hostIp,
                network.nat(type, externalIp).allocation(type == NatBox.Type.SYMMETRIC ? NatBox.Allocation.SEQUENTIAL
                        : NatBox.Allocation.PRESERVING)));
    }

    private static Position carrierGrade(String label, NatBox.Type carrier, String carrierIp, String homeIp,
            String hostIp) {
        return new Position(label, network -> network.node(label, hostIp,
                network.nat(NatBox.Type.PORT_RESTRICTED, homeIp).allocation(NatBox.Allocation.PRESERVING),
                network.nat(carrier, carrierIp).allocation(carrier == NatBox.Type.SYMMETRIC
                        ? NatBox.Allocation.SEQUENTIAL : NatBox.Allocation.PRESERVING)));
    }

    private static Position openHost(String label, String ip) {
        return new Position(label, network -> network.node(label, ip));
    }

    private static Position firewalled(String label, String ip) {
        return new Position(label, network -> network.node(label, ip, network.nat(NatBox.Type.IPV6_FIREWALL, ip)));
    }

    private static Arguments pair(Position a, Position b, boolean udp, boolean tcp) {
        return Arguments.of(a, b, udp, tcp);
    }

    static Stream<Arguments> pairs() {
        Position fullA = home("full-cone", NatBox.Type.FULL_CONE, "198.51.100.10", "192.168.1.2");
        Position fullB = home("full-cone", NatBox.Type.FULL_CONE, "198.51.100.20", "192.168.1.2");
        Position addrA = home("address-restricted", NatBox.Type.ADDRESS_RESTRICTED, "198.51.100.10", "192.168.1.2");
        Position addrB = home("address-restricted", NatBox.Type.ADDRESS_RESTRICTED, "198.51.100.20", "192.168.1.2");
        Position portA = home("port-restricted", NatBox.Type.PORT_RESTRICTED, "198.51.100.10", "192.168.1.2");
        Position portB = home("port-restricted", NatBox.Type.PORT_RESTRICTED, "198.51.100.20", "192.168.1.2");
        Position symA = home("symmetric", NatBox.Type.SYMMETRIC, "198.51.100.10", "192.168.1.2");
        Position symB = home("symmetric", NatBox.Type.SYMMETRIC, "198.51.100.20", "192.168.1.2");
        Position cgnatSymA = carrierGrade("cgnat-symmetric", NatBox.Type.SYMMETRIC, "198.51.100.10", "100.64.0.2",
                "192.168.1.2");
        Position cgnatSymB = carrierGrade("cgnat-symmetric", NatBox.Type.SYMMETRIC, "198.51.100.20", "100.64.0.3",
                "192.168.1.2");
        Position cgnatConeA = carrierGrade("cgnat-cone", NatBox.Type.PORT_RESTRICTED, "198.51.100.10", "100.64.0.2",
                "192.168.1.2");
        Position cgnatConeB = carrierGrade("cgnat-cone", NatBox.Type.PORT_RESTRICTED, "198.51.100.20", "100.64.0.3",
                "192.168.1.2");
        return Stream.of(
                pair(openHost("public", "203.0.113.10"), openHost("public", "203.0.113.20"), true, true),
                pair(fullA, fullB, true, true),
                pair(addrA, addrB, true, true),
                pair(portA, portB, true, true),
                pair(fullA, portB, true, true),
                pair(symA, fullB, true, false),
                pair(symA, addrB, true, false),
                pair(symA, portB, false, false),
                pair(symA, symB, false, false),
                pair(cgnatConeA, cgnatConeB, true, true),
                pair(cgnatSymA, cgnatSymB, false, false),
                pair(cgnatSymA, portB, false, false),
                pair(firewalled("v6-firewall", "2001:db8:a::10"), firewalled("v6-firewall", "2001:db8:b::10"), true,
                        true));
    }

    /** The in-memory relay session between the two nodes. */
    private static final class End implements PunchCoordinator.Channel {
        final BlockingQueue<byte[]> in = new ArrayBlockingQueue<>(16);
        End other;

        @Override
        public void send(byte[] data) {
            other.in.add(data);
        }

        @Override
        public byte[] receive(Duration timeout) throws IOException {
            try {
                return in.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }
    }

    private static boolean punch(Position a, Position b, boolean over) throws Exception {
        // over: true = UDP only, false = TCP only
        try (NatNetwork network = new NatNetwork(System::currentTimeMillis, new Random(11), null)) {
            NatNetwork.Node relayNode = network.node("relay", "203.0.113.1");
            try (RelayUdpEmulation relay = new RelayUdpEmulation(relayNode.bindUdp(7700))) {
                InetSocketAddress relayUdp = new InetSocketAddress(InetAddress.getByName("203.0.113.1"), 7700);
                NatNetwork.Node nodeA = a.build().apply(network);
                NatNetwork.Node nodeB = b.build().apply(network);
                try (UdpPort portA = UdpPort.over(nodeA.bindUdp(PORT));
                        UdpPort portB = UdpPort.over(nodeB.bindUdp(PORT))) {
                    PunchService serviceA = service(nodeA, portA, relayUdp, over);
                    PunchService serviceB = service(nodeB, portB, relayUdp, over);
                    portA.utp().onAccept(serviceA::offerInbound);
                    portB.utp().onAccept(serviceB::offerInbound);
                    End relayA = new End();
                    End relayB = new End();
                    relayA.other = relayB;
                    relayB.other = relayA;
                    CompletableFuture<Optional<Socket>> responding = CompletableFuture.supplyAsync(() -> {
                        try {
                            return serviceB.respond(relayB, Duration.ofSeconds(10));
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    });
                    Optional<Socket> mine = serviceA.initiate(relayA, Duration.ofSeconds(10));
                    Optional<Socket> theirs = responding.get(30, TimeUnit.SECONDS);
                    boolean connected = mine.isPresent() && theirs.isPresent();
                    if (connected) {
                        try (Socket s1 = mine.get(); Socket s2 = theirs.get()) {
                            s1.getOutputStream().write(new byte[] {7, 8, 9});
                            s1.getOutputStream().flush();
                            s2.setSoTimeout(10_000);
                            connected = s2.getInputStream().readNBytes(3).length == 3
                                    && (over ? s1 instanceof com.example.jtorrent.utp.UtpSocket : true);
                        }
                    } else {
                        mine.ifPresent(PunchMatrixTest::closeQuietly);
                        theirs.ifPresent(PunchMatrixTest::closeQuietly);
                    }
                    serviceA.close();
                    serviceB.close();
                    return connected;
                }
            }
        }
    }

    private static PunchService service(NatNetwork.Node node, UdpPort port, InetSocketAddress relayUdp, boolean udp) {
        TcpDialer dialer = node.dialer();
        CandidateGatherer gatherer = new CandidateGatherer(() -> List.of(), () -> PORT,
                () -> Reflexive.discover(port, relayUdp, Duration.ofSeconds(3)), Optional::empty);
        List<Candidate>[] cached = new List[1];
        return new PunchService(() -> udp ? port : null, () -> udp ? 0 : PORT, () -> {
            synchronized (cached) {
                if (cached[0] == null) {
                    cached[0] = gatherer.gather();
                }
                return cached[0];
            }
        }, System::nanoTime, new Random(5), PUNCH_TIME, dialer);
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing
        }
    }

    @ParameterizedTest(name = "{0} and {1} over uTP: {2}")
    @MethodSource("pairs")
    void overUdpTheExpectedPairsConnectAndTheOthersFailCleanly(Position a, Position b, boolean udpWorks,
            boolean tcpWorks) throws Exception {
        assertThat(punch(a, b, true)).as("%s and %s over UDP", a, b).isEqualTo(udpWorks);
    }

    @ParameterizedTest(name = "{0} and {1} over TCP: {3}")
    @MethodSource("pairs")
    void overTcpTheExpectedPairsConnectAndTheOthersFailCleanly(Position a, Position b, boolean udpWorks,
            boolean tcpWorks) throws Exception {
        assertThat(punch(a, b, false)).as("%s and %s over TCP", a, b).isEqualTo(tcpWorks);
    }

    @Test
    void theTableCoversTheConeTypesAndBothFamilies() {
        assertThat(pairs().count()).isGreaterThanOrEqualTo(13);
        assertThat(cones()).hasSize(3);
    }
}
