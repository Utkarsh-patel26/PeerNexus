package com.example.jtorrent.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.BencodeParser;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** IPv6 peers in an HTTP tracker reply (BEP 7): 18 bytes each in {@code peers6}. */
class HttpTrackerPeers6Test {

    private static byte[] compact6(String address, int port) throws Exception {
        byte[] ip = InetAddress.getByName(address).getAddress();
        byte[] entry = java.util.Arrays.copyOf(ip, 18);
        entry[16] = (byte) (port >> 8);
        entry[17] = (byte) port;
        return entry;
    }

    private static List<InetSocketAddress> parse(Map<String, Object> reply) throws Exception {
        try (HttpTrackerClient client = new HttpTrackerClient(URI.create("http://127.0.0.1:1/announce"))) {
            return client.parseResponse(BencodeParser.encode(reply)).peers().stream()
                    .map(PeerEndpoint::address).toList();
        }
    }

    @Test
    void peers6AreReadNextToTheIpv4Peers() throws Exception {
        Map<String, Object> reply = new HashMap<>();
        reply.put("interval", 1800L);
        reply.put("peers", new byte[] {1, 2, 3, 4, 0x1A, (byte) 0xE1});
        byte[] both = new byte[36];
        System.arraycopy(compact6("2001:db8::1", 6881), 0, both, 0, 18);
        System.arraycopy(compact6("::1", 51413), 0, both, 18, 18);
        reply.put("peers6", both);

        assertThat(parse(reply)).containsExactly(
                new InetSocketAddress(InetAddress.getByName("1.2.3.4"), 6881),
                new InetSocketAddress(InetAddress.getByName("2001:db8::1"), 6881),
                new InetSocketAddress(InetAddress.getByName("::1"), 51413));
    }

    @Test
    void aTrackerThatSendsOnlyPeers6IsUnderstood() throws Exception {
        Map<String, Object> reply = new HashMap<>();
        reply.put("interval", 900L);
        reply.put("peers6", compact6("fe80::2", 80));

        assertThat(parse(reply)).containsExactly(new InetSocketAddress(InetAddress.getByName("fe80::2"), 80));
    }

    @Test
    void aPeers6ListWithAPartialEntryGivesNoPeersAndDoesNotHideTheIpv4Ones() throws Exception {
        Map<String, Object> reply = new HashMap<>();
        reply.put("interval", 900L);
        reply.put("peers", new byte[] {9, 9, 9, 9, 0, 80});
        reply.put("peers6", new byte[19]);

        assertThat(parse(reply)).containsExactly(new InetSocketAddress(InetAddress.getByName("9.9.9.9"), 80));
    }
}
