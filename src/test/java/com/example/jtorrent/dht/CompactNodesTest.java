package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompactNodesTest {

    private static byte[] id(int fill) {
        byte[] id = new byte[20];
        java.util.Arrays.fill(id, (byte) fill);
        return id;
    }

    @Test
    void ipv4NodesAreTwentySixBytesEach() throws Exception {
        Contact a = new Contact(id(1), new InetSocketAddress(InetAddress.getByAddress(new byte[] {10, 0, 0, 7}), 6881));
        Contact b = new Contact(id(2), new InetSocketAddress(InetAddress.getByAddress(new byte[] {(byte) 192, (byte) 168, 1, 2}), 51413));

        byte[] compact = CompactNodes.encode4(List.of(a, b));

        assertThat(compact).hasSize(52);
        assertThat(java.util.Arrays.copyOfRange(compact, 20, 26))
                .containsExactly(10, 0, 0, 7, 0x1A, (byte) 0xE1);
        List<Contact> decoded = CompactNodes.decode4(compact);
        assertThat(decoded).hasSize(2);
        assertThat(decoded.get(0).id).isEqualTo(id(1));
        assertThat(decoded.get(0).address).isEqualTo(a.address);
        assertThat(decoded.get(1).address).isEqualTo(b.address);
    }

    @Test
    void ipv6NodesAreThirtyEightBytesEachAndIpv4NodesAreLeftOut() throws Exception {
        Contact v6 = new Contact(id(3), new InetSocketAddress(InetAddress.getByName("2001:db8::1"), 6881));
        Contact v4 = new Contact(id(4), new InetSocketAddress(InetAddress.getByAddress(new byte[] {1, 2, 3, 4}), 80));

        byte[] compact6 = CompactNodes.encode6(List.of(v6, v4));
        byte[] compact4 = CompactNodes.encode4(List.of(v6, v4));

        assertThat(compact6).hasSize(38);
        assertThat(compact4).hasSize(26);
        List<Contact> decoded = CompactNodes.decode6(compact6);
        assertThat(decoded).hasSize(1);
        assertThat(decoded.get(0).address).isEqualTo(v6.address);
        assertThat(decoded.get(0).id).isEqualTo(id(3));
    }

    @Test
    void trailingPartialEntryIsIgnored() throws Exception {
        Contact a = new Contact(id(1), new InetSocketAddress(InetAddress.getByAddress(new byte[] {10, 0, 0, 7}), 6881));
        byte[] compact = java.util.Arrays.copyOf(CompactNodes.encode4(List.of(a)), 30);

        assertThat(CompactNodes.decode4(compact)).hasSize(1);
    }

    @Test
    void nullAndEmptyDecodeToNothing() {
        assertThat(CompactNodes.decode4(null)).isEmpty();
        assertThat(CompactNodes.decode4(new byte[0])).isEmpty();
        assertThat(CompactNodes.decode6(null)).isEmpty();
    }
}
