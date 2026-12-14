package com.example.jtorrent.net;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.Socket;
import org.junit.jupiter.api.Test;

class PathKindTest {

    private static PathKind of(String address) throws Exception {
        return PathKind.of(InetAddress.getByName(address));
    }

    @Test
    void privateLinkLocalLoopbackAndSharedCarrierAddressesAreOnTheLocalNetwork() throws Exception {
        assertThat(of("192.168.1.20")).isEqualTo(PathKind.LAN);
        assertThat(of("10.1.2.3")).isEqualTo(PathKind.LAN);
        assertThat(of("172.16.5.5")).isEqualTo(PathKind.LAN);
        assertThat(of("169.254.3.4")).isEqualTo(PathKind.LAN);
        assertThat(of("127.0.0.1")).isEqualTo(PathKind.LAN);
        assertThat(of("fe80::1")).isEqualTo(PathKind.LAN);
        assertThat(of("fd12:3456::1")).as("unique local").isEqualTo(PathKind.LAN);
        assertThat(of("100.64.1.1")).as("carrier-grade NAT range").isEqualTo(PathKind.LAN);
        assertThat(of("100.127.255.254")).isEqualTo(PathKind.LAN);
    }

    @Test
    void publicAddressesAreDirectByFamilyAndTheEdgesOfThePrivateRangesAreNotLocal() throws Exception {
        assertThat(of("203.0.113.9")).isEqualTo(PathKind.DIRECT_IPV4);
        assertThat(of("2001:db8::7")).isEqualTo(PathKind.DIRECT_IPV6);
        assertThat(of("100.63.255.255")).as("just below the shared range").isEqualTo(PathKind.DIRECT_IPV4);
        assertThat(of("100.128.0.1")).as("just above it").isEqualTo(PathKind.DIRECT_IPV4);
        assertThat(of("172.32.0.1")).isEqualTo(PathKind.DIRECT_IPV4);
    }

    @Test
    void aRelayedSocketIsRelayWhateverElseIsTrueAndAPunchedOneIsPunched() {
        Socket relayed = new RelaySocket((remote, timeout) -> null);

        assertThat(PathKind.of(relayed, true)).isEqualTo(PathKind.RELAY);
        assertThat(PathKind.of(new Socket(), true)).isEqualTo(PathKind.PUNCHED);
        assertThat(PathKind.of(new Socket(), false)).as("not connected: nothing to tell it by")
                .isEqualTo(PathKind.DIRECT_IPV4);
    }

    @Test
    void theLabelsAreTheOnesTheUserSees() {
        assertThat(java.util.Arrays.stream(PathKind.values()).map(PathKind::label))
                .containsExactly("LAN", "direct IPv6", "direct IPv4", "punched", "relay");
    }
}
