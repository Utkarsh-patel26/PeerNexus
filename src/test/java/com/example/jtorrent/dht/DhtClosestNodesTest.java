package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** get_peers (no peers known) and find_node answer with the K=8 XOR-closest nodes, compact encoded. */
@Timeout(30)
class DhtClosestNodesTest {

    private record Seeded(byte[] id, InetSocketAddress address) {
    }

    private DhtNode node;
    private KrpcTestClient client;
    private final List<Seeded> seeded = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        node = new DhtNode(DhtSettings.loopback().random(new Random(5)));
        client = new KrpcTestClient();
        Random random = new Random(99);
        // 20 nodes, each in a different bucket (highest differing bit with our id), random below that bit
        for (int i = 0; i < 20; i++) {
            int bit = 20 + i * 7; // highest bit that differs from our id, counted from the least significant end
            byte[] id = node.getNodeId().clone();
            int byteIndex = 19 - bit / 8;
            int bitInByte = bit % 8;
            id[byteIndex] ^= (byte) (1 << bitInByte);
            int lowerMask = (1 << bitInByte) - 1;
            id[byteIndex] = (byte) ((id[byteIndex] & ~lowerMask) | (random.nextInt(256) & lowerMask));
            for (int b = byteIndex + 1; b < 20; b++) {
                id[b] = (byte) random.nextInt(256);
            }
            InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 20_000 + i);
            seeded.add(new Seeded(id, address));
            node.addNode(id, address);
        }
    }

    @AfterEach
    void tearDown() {
        client.close();
        node.close();
    }

    private List<Seeded> expectedClosest(byte[] target) {
        return seeded.stream()
                .sorted(Comparator.comparing(s -> new BigInteger(1, xor(s.id(), target))))
                .limit(8).toList();
    }

    private static byte[] xor(byte[] a, byte[] b) {
        byte[] out = new byte[20];
        for (int i = 0; i < 20; i++) {
            out[i] = (byte) (a[i] ^ b[i]);
        }
        return out;
    }

    private static List<Seeded> decode(byte[] compact) {
        List<Seeded> nodes = new ArrayList<>();
        for (int offset = 0; offset + 26 <= compact.length; offset += 26) {
            byte[] id = java.util.Arrays.copyOfRange(compact, offset, offset + 20);
            String ip = (compact[offset + 20] & 0xFF) + "." + (compact[offset + 21] & 0xFF) + "."
                    + (compact[offset + 22] & 0xFF) + "." + (compact[offset + 23] & 0xFF);
            int port = ((compact[offset + 24] & 0xFF) << 8) | (compact[offset + 25] & 0xFF);
            nodes.add(new Seeded(id, new InetSocketAddress(ip, port)));
        }
        return nodes;
    }

    private void assertClosest(Map<String, Object> reply, byte[] target) {
        assertThat(KrpcTestClient.type(reply)).isEqualTo("r");
        byte[] compact = (byte[]) KrpcTestClient.reply(reply).get("nodes");
        assertThat(compact).as("8 nodes x 26 bytes").hasSize(8 * 26);
        List<Seeded> expected = expectedClosest(target);
        List<Seeded> actual = decode(compact);
        assertThat(actual).extracting(s -> new BigInteger(1, s.id()))
                .containsExactlyElementsOf(expected.stream().map(s -> new BigInteger(1, s.id())).toList());
        assertThat(actual).extracting(Seeded::address)
                .containsExactlyElementsOf(expected.stream().map(Seeded::address).toList());
    }

    @Test
    void getPeersWithoutKnownPeersReturnsTheEightClosestNodes() throws Exception {
        byte[] target = "targetinfohash-12345".getBytes();

        assertClosest(client.call(node, "get_peers", Map.of("info_hash", target)), target);
    }

    @Test
    void findNodeReturnsTheEightClosestNodes() throws Exception {
        byte[] target = "another-target-hash!".getBytes();

        assertClosest(client.call(node, "find_node", Map.of("target", target)), target);
    }

    @Test
    void findNodeWithoutTargetIsAProtocolError() throws Exception {
        Map<String, Object> reply = client.call(node, "find_node", Map.of());

        assertThat(KrpcTestClient.type(reply)).isEqualTo("e");
        assertThat(KrpcTestClient.errorCode(reply)).isEqualTo(203);
    }

    @Test
    void unknownQueryIsMethodUnknown() throws Exception {
        Map<String, Object> reply = client.call(node, "no_such_query", Map.of());

        assertThat(KrpcTestClient.type(reply)).isEqualTo("e");
        assertThat(KrpcTestClient.errorCode(reply)).isEqualTo(204);
    }
}
