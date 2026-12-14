package com.example.jtorrent.nat;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.support.nat.NatBox;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The emulated devices behave as the textbook says, replayed with a manual clock and a seeded generator. */
class NatBoxTest {

    private final AtomicLong clock = new AtomicLong(1_000);

    private static InetSocketAddress at(String ip, int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(ip), port);
    }

    private NatBox box(NatBox.Type type) throws Exception {
        return new NatBox(type, InetAddress.getByName("198.51.100.1"), clock::get, new Random(5));
    }

    @Test
    void aFullConeLetsAnyoneReachTheMappedPortOnceTheInsideHostHasSent() throws Exception {
        NatBox nat = box(NatBox.Type.FULL_CONE);
        InetSocketAddress inside = at("192.168.1.2", 6881);
        InetSocketAddress mapped = nat.outbound(inside, at("203.0.113.5", 80));

        assertThat(mapped.getAddress().getHostAddress()).isEqualTo("198.51.100.1");
        assertThat(nat.inbound(mapped, at("203.0.113.99", 1234))).contains(inside);
        assertThat(nat.outbound(inside, at("203.0.113.6", 81))).as("one mapping for every destination")
                .isEqualTo(mapped);
    }

    @Test
    void anAddressRestrictedNatAnswersOnlyAddressesTheHostSentToButOnAnyPort() throws Exception {
        NatBox nat = box(NatBox.Type.ADDRESS_RESTRICTED);
        InetSocketAddress inside = at("192.168.1.2", 6881);
        InetSocketAddress mapped = nat.outbound(inside, at("203.0.113.5", 80));

        assertThat(nat.inbound(mapped, at("203.0.113.5", 9999))).contains(inside);
        assertThat(nat.inbound(mapped, at("203.0.113.6", 80))).isEmpty();
    }

    @Test
    void aPortRestrictedNatAnswersOnlyTheExactAddressAndPort() throws Exception {
        NatBox nat = box(NatBox.Type.PORT_RESTRICTED);
        InetSocketAddress inside = at("192.168.1.2", 6881);
        InetSocketAddress mapped = nat.outbound(inside, at("203.0.113.5", 80));

        assertThat(nat.inbound(mapped, at("203.0.113.5", 80))).contains(inside);
        assertThat(nat.inbound(mapped, at("203.0.113.5", 81))).isEmpty();
    }

    @Test
    void aSymmetricNatMapsEveryDestinationToAnotherPortAndOnlyThatDestinationAnswers() throws Exception {
        NatBox nat = box(NatBox.Type.SYMMETRIC);
        InetSocketAddress inside = at("192.168.1.2", 6881);
        InetSocketAddress toRelay = nat.outbound(inside, at("203.0.113.5", 7700));
        InetSocketAddress toPeer = nat.outbound(inside, at("203.0.113.9", 6881));

        assertThat(toPeer.getPort()).as("the address the relay saw is not the one the peer sees").isNotEqualTo(
                toRelay.getPort());
        assertThat(nat.inbound(toPeer, at("203.0.113.9", 6881))).contains(inside);
        assertThat(nat.inbound(toPeer, at("203.0.113.5", 7700))).isEmpty();
        assertThat(nat.outbound(inside, at("203.0.113.9", 6881))).as("the same destination keeps its mapping")
                .isEqualTo(toPeer);
    }

    @Test
    void sequentialAllocationCountsUpAndRandomAllocationFollowsTheSeed() throws Exception {
        NatBox sequential = box(NatBox.Type.FULL_CONE);
        int first = sequential.outbound(at("192.168.1.2", 1), at("203.0.113.5", 80)).getPort();
        int second = sequential.outbound(at("192.168.1.2", 2), at("203.0.113.5", 80)).getPort();
        assertThat(second).isEqualTo(first + 1);

        NatBox a = box(NatBox.Type.FULL_CONE).allocation(NatBox.Allocation.RANDOM);
        NatBox b = box(NatBox.Type.FULL_CONE).allocation(NatBox.Allocation.RANDOM);
        int pa = a.outbound(at("192.168.1.2", 1), at("203.0.113.5", 80)).getPort();
        int pb = b.outbound(at("192.168.1.2", 1), at("203.0.113.5", 80)).getPort();
        assertThat(pa).as("the same seed gives the same port").isEqualTo(pb);
        assertThat(pa).isNotEqualTo(first);
    }

    @Test
    void aMappingExpiresWhenIdleAndSendingRefreshesIt() throws Exception {
        NatBox nat = box(NatBox.Type.FULL_CONE).timeout(30_000);
        InetSocketAddress inside = at("192.168.1.2", 6881);
        InetSocketAddress mapped = nat.outbound(inside, at("203.0.113.5", 80));

        clock.addAndGet(29_000);
        nat.outbound(inside, at("203.0.113.5", 80)); // keep-alive
        clock.addAndGet(29_000);
        assertThat(nat.inbound(mapped, at("203.0.113.5", 80))).as("refreshed, so still open").contains(inside);

        clock.addAndGet(31_000);
        assertThat(nat.inbound(mapped, at("203.0.113.5", 80))).as("idle for longer than the timeout").isEmpty();
        assertThat(nat.mappingCount()).isZero();
    }

    @Test
    void anIpv6FirewallKeepsTheAddressAndLetsBackOnlyWhatWasSentTo() throws Exception {
        NatBox firewall = box(NatBox.Type.IPV6_FIREWALL);
        InetSocketAddress host = at("2001:db8::10", 6881);
        InetSocketAddress seen = firewall.outbound(host, at("2001:db8:1::20", 6881));

        assertThat(seen).as("no translation").isEqualTo(host);
        assertThat(firewall.inbound(host, at("2001:db8:1::20", 6881))).contains(host);
        assertThat(firewall.inbound(host, at("2001:db8:1::21", 6881))).isEmpty();
        assertThat(firewall.inbound(at("2001:db8::10", 7000), at("2001:db8:1::20", 6881))).as("another port is closed")
                .isEmpty();
    }
}
