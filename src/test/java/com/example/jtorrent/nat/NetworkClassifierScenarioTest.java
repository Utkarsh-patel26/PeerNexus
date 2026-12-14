package com.example.jtorrent.nat;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.holepunch.Reflexive;
import com.example.jtorrent.net.NetworkClassifier;
import com.example.jtorrent.net.NetworkClassifier.Facts;
import com.example.jtorrent.net.NetworkClassifier.Observation;
import com.example.jtorrent.net.NetworkReport;
import com.example.jtorrent.support.nat.NatBox;
import com.example.jtorrent.support.nat.NatNetwork;
import com.example.jtorrent.support.nat.RelayUdpEmulation;
import com.example.jtorrent.utp.UdpPort;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The reachability check run against emulated networks: the relays are emulated public nodes that say what address a
 * datagram came from, and the classifier is given only what they said.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class NetworkClassifierScenarioTest {

    private static final int PORT = 6881;

    /** The report for a node built by {@code build}, asked by {@code relays} relays. */
    private static NetworkReport check(Function<NatNetwork, NatNetwork.Node> build, int relays,
            Optional<InetAddress> routerExternal, Optional<String> mapping) throws Exception {
        try (NatNetwork network = new NatNetwork(System::currentTimeMillis, new Random(3), null)) {
            List<RelayUdpEmulation> emulations = new ArrayList<>();
            List<InetSocketAddress> addresses = new ArrayList<>();
            try {
                for (int i = 0; i < relays; i++) {
                    String ip = "203.0.113." + (1 + i);
                    emulations.add(new RelayUdpEmulation(network.node("relay" + i, ip).bindUdp(7700)));
                    addresses.add(new InetSocketAddress(InetAddress.getByName(ip), 7700));
                }
                NatNetwork.Node node = build.apply(network);
                List<Observation> seen = new ArrayList<>();
                try (UdpPort port = UdpPort.over(node.bindUdp(PORT))) {
                    for (InetSocketAddress relay : addresses) {
                        Reflexive.discover(port, relay, Duration.ofSeconds(3))
                                .ifPresent(mapped -> seen.add(new Observation(relay.toString(), mapped)));
                    }
                }
                return NetworkClassifier.classify(new Facts(List.of(node.address()), PORT, seen, mapping, routerExternal,
                        relays == 0 ? null : "tcp://relay.example.org:7700", relays > 0, relays > 0 ? 23 : -1));
            } finally {
                emulations.forEach(RelayUdpEmulation::close);
            }
        }
    }

    private static NatBox box(NatNetwork network, NatBox.Type type, String external, NatBox.Allocation allocation) {
        return network.nat(type, external).allocation(allocation);
    }

    @Test
    void aComputerWithAPublicAddressHasNoNatAndExpectsDirectConnections() throws Exception {
        NetworkReport report = check(network -> network.node("host", "198.51.100.77"), 2, Optional.empty(),
                Optional.empty());

        assertThat(report.nat()).isEqualTo(NetworkReport.Nat.NONE);
        assertThat(report.outcome()).isEqualTo(NetworkReport.Outcome.DIRECT_LIKELY);
        assertThat(report.carrierGradeNat()).isFalse();
        assertThat(report.publicAddresses()).containsExactly("198.51.100.77:6881");
    }

    @Test
    void aConeNatIsRecognisedFromTwoRelaysAndExpectsDirectConnections() throws Exception {
        NetworkReport report = check(network -> network.node("host", "192.168.1.2",
                box(network, NatBox.Type.PORT_RESTRICTED, "198.51.100.10", NatBox.Allocation.PRESERVING)), 2,
                Optional.empty(), Optional.empty());

        assertThat(report.nat()).isEqualTo(NetworkReport.Nat.ENDPOINT_INDEPENDENT);
        assertThat(report.mappingDestinations()).isEqualTo(2);
        assertThat(report.outcome()).isEqualTo(NetworkReport.Outcome.DIRECT_LIKELY);
        assertThat(report.publicAddresses()).hasSize(1);
    }

    @Test
    void aSymmetricNatIsRecognisedFromTwoRelaysAndExpectsTheRelay() throws Exception {
        NetworkReport report = check(network -> network.node("host", "192.168.1.2",
                box(network, NatBox.Type.SYMMETRIC, "198.51.100.10", NatBox.Allocation.SEQUENTIAL)), 2,
                Optional.empty(), Optional.empty());

        assertThat(report.nat()).isEqualTo(NetworkReport.Nat.SYMMETRIC);
        assertThat(report.outcome()).isEqualTo(NetworkReport.Outcome.RELAY_MOSTLY);
        assertThat(report.publicAddresses()).as("a different outside port for each relay").hasSize(2);
    }

    @Test
    void withOneRelayConeAndSymmetricCannotBeToldApartAndTheReportSaysSo() throws Exception {
        NetworkReport report = check(network -> network.node("host", "192.168.1.2",
                box(network, NatBox.Type.SYMMETRIC, "198.51.100.10", NatBox.Allocation.SEQUENTIAL)), 1,
                Optional.empty(), Optional.empty());

        assertThat(report.nat()).isEqualTo(NetworkReport.Nat.UNDETERMINED);
        assertThat(report.advice()).anyMatch(line -> line.contains("second relay"));
    }

    @Test
    void aRouterWhoseOutsideAddressIsInTheCarrierRangeIsBehindCarrierGradeNat() throws Exception {
        NetworkReport report = check(network -> network.node("host", "192.168.1.2",
                box(network, NatBox.Type.PORT_RESTRICTED, "100.64.0.2", NatBox.Allocation.PRESERVING),
                box(network, NatBox.Type.SYMMETRIC, "198.51.100.10", NatBox.Allocation.SEQUENTIAL)), 2,
                Optional.of(InetAddress.getByName("100.64.0.2")), Optional.empty());

        assertThat(report.carrierGradeNat()).isTrue();
        assertThat(report.carrierGradeReason()).contains("100.64.0.2").contains("100.64.0.0/10");
        assertThat(report.outcome()).isEqualTo(NetworkReport.Outcome.RELAY_MOSTLY);
    }

    @Test
    void aRouterWhoseOutsideAddressIsPrivateIsBehindAnotherNat() throws Exception {
        NetworkReport report = check(network -> network.node("host", "192.168.1.2",
                box(network, NatBox.Type.PORT_RESTRICTED, "198.51.100.10", NatBox.Allocation.PRESERVING)), 2,
                Optional.of(InetAddress.getByName("10.20.30.40")), Optional.empty());

        assertThat(report.carrierGradeNat()).isTrue();
        assertThat(report.carrierGradeReason()).contains("10.20.30.40").contains("private address");
    }

    @Test
    void aRouterThatReportsADifferentAddressFromTheOneTheRelaySeesIsDoubleNat() throws Exception {
        NetworkReport report = check(network -> network.node("host", "192.168.1.2",
                box(network, NatBox.Type.PORT_RESTRICTED, "198.51.100.10", NatBox.Allocation.PRESERVING)), 2,
                Optional.of(InetAddress.getByName("198.51.100.99")), Optional.empty());

        assertThat(report.carrierGradeNat()).isTrue();
        assertThat(report.carrierGradeReason()).contains("198.51.100.99").contains("198.51.100.10");
    }

    @Test
    void anAgreeingRouterAddressIsNotCarrierGradeNat() throws Exception {
        NetworkReport report = check(network -> network.node("host", "192.168.1.2",
                box(network, NatBox.Type.PORT_RESTRICTED, "198.51.100.10", NatBox.Allocation.PRESERVING)), 2,
                Optional.of(InetAddress.getByName("198.51.100.10")), Optional.of("UPNP"));

        assertThat(report.carrierGradeNat()).isFalse();
        assertThat(report.portMappingMethod()).isEqualTo("UPNP");
        assertThat(report.outcome()).isEqualTo(NetworkReport.Outcome.DIRECT_LIKELY);
        assertThat(report.advice()).noneMatch(line -> line.contains("UPnP"));
    }

    @Test
    void noRelayAnsweringLeavesTheNatUnknownAndAdvisesConfiguringOne() throws Exception {
        NetworkReport report = check(network -> network.node("host", "192.168.1.2",
                box(network, NatBox.Type.PORT_RESTRICTED, "198.51.100.10", NatBox.Allocation.PRESERVING)), 0,
                Optional.empty(), Optional.empty());

        assertThat(report.nat()).isEqualTo(NetworkReport.Nat.UNKNOWN);
        assertThat(report.outcome()).isEqualTo(NetworkReport.Outcome.UNKNOWN);
        assertThat(report.relay()).isNull();
        assertThat(report.advice()).anyMatch(line -> line.contains("\"relays\""));
    }

    @Test
    void theAddressFamiliesComeFromTheComputersOwnAddresses() throws Exception {
        Facts facts = new Facts(List.of(InetAddress.getByName("192.168.1.5"), InetAddress.getByName("fe80::1"),
                InetAddress.getByName("fd00::5"), InetAddress.getByName("2001:db8::5")), PORT, List.of(),
                Optional.empty(), Optional.empty(), null, false, -1);
        NetworkReport onlyLinkLocal = NetworkClassifier.classify(new Facts(List.of(InetAddress.getByName("fe80::1"),
                InetAddress.getByName("fd00::5"), InetAddress.getByName("127.0.0.1")), PORT, List.of(),
                Optional.empty(), Optional.empty(), null, false, -1));

        assertThat(NetworkClassifier.classify(facts).ipv4()).isTrue();
        assertThat(NetworkClassifier.classify(facts).ipv6()).as("a global address").isTrue();
        assertThat(onlyLinkLocal.ipv4()).isFalse();
        assertThat(onlyLinkLocal.ipv6()).as("link-local and unique-local do not count").isFalse();
    }

    @Test
    void theReportAsJsonAndTextCarriesTheOutcome() throws Exception {
        NetworkReport report = check(network -> network.node("host", "192.168.1.2",
                box(network, NatBox.Type.SYMMETRIC, "198.51.100.10", NatBox.Allocation.SEQUENTIAL)), 2,
                Optional.empty(), Optional.empty());

        assertThat(report.toJson()).containsEntry("nat", "SYMMETRIC").containsEntry("outcome", "RELAY_MOSTLY")
                .containsEntry("outcomeText", "Will use relay for most peers");
        assertThat(report.toText()).contains("Expected: Will use relay for most peers").contains("symmetric NAT")
                .contains("tcp://relay.example.org:7700 (reachable, 23 ms)");
    }
}
