package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** BEP 44 across thirty real nodes on loopback, joined in a chain so that no node knows more than its neighbours. */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class DhtMutableItemsTest {

    private static final int NODES = 30;
    private static final byte[] SALT = "pnx1".getBytes(StandardCharsets.US_ASCII);

    @TempDir
    Path tempDir;

    private final List<DhtNode> nodes = new ArrayList<>();
    private NodeIdentity identity;
    private KrpcTestClient client;

    @BeforeEach
    void startNetwork() throws Exception {
        identity = new IdentityStore(tempDir).loadOrCreate();
        client = new KrpcTestClient();
        for (int i = 0; i < NODES; i++) {
            DhtNode node = new DhtNode(DhtSettings.loopback().random(new Random(7_000 + i))
                    .requestTimeoutMillis(1_500).bootstrapBackoffMillis(10));
            nodes.add(node);
            if (i > 0) {
                assertThat(node.bootstrap(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(),
                        nodes.get(i - 1).getPort())))).as("node %d joins", i).isTrue();
            }
        }
    }

    @AfterEach
    void tearDown() {
        client.close();
        nodes.forEach(DhtNode::close);
    }

    private byte[] token(DhtNode node, byte[] target) throws Exception {
        return (byte[]) KrpcTestClient.reply(client.call(node, "get", Map.of("target", target))).get("token");
    }

    private Map<String, Object> put(DhtNode node, MutableItem item, byte[] token) throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("k", item.key());
        args.put("seq", item.seq());
        args.put("sig", item.signature());
        args.put("token", token);
        args.put("v", item.value());
        if (item.salt().length > 0) {
            args.put("salt", item.salt());
        }
        return client.call(node, "put", args);
    }

    @Test
    void anItemPublishedAtOneEndOfThirtyNodesIsFoundFromTheOtherEnd() throws Exception {
        byte[] value = "wss://relay.example.org".getBytes(StandardCharsets.US_ASCII);

        int stored = nodes.get(0).putMutable(identity, SALT, value, 1);

        assertThat(stored).as("nodes that took it").isGreaterThanOrEqualTo(2);
        MutableItem found = nodes.get(NODES - 1).getMutable(identity.nodeId(), SALT).orElseThrow();
        assertThat(found.value()).isEqualTo(value);
        assertThat(found.seq()).isEqualTo(1);
        assertThat(found.verify()).isTrue();
        assertThat(found.key()).isEqualTo(identity.nodeId());
    }

    @Test
    void aNewerPublicationReplacesTheOldOneEverywhereAndAnOlderOneChangesNothing() throws Exception {
        nodes.get(0).putMutable(identity, SALT, "old".getBytes(), 5);
        nodes.get(0).putMutable(identity, SALT, "new".getBytes(), 6);

        int staleStored = nodes.get(3).putMutable(identity, SALT, "stale".getBytes(), 4);

        assertThat(staleStored).as("a lower sequence number is refused by every node").isZero();
        MutableItem found = nodes.get(NODES - 1).getMutable(identity.nodeId(), SALT).orElseThrow();
        assertThat(found.value()).isEqualTo("new".getBytes());
        assertThat(found.seq()).isEqualTo(6);
    }

    @Test
    void aForgedSignatureIsAnsweredWithErrorAndNothingIsStored() throws Exception {
        MutableItem real = MutableItem.sign(identity, SALT, "real".getBytes(), 1);
        MutableItem forged = new MutableItem(real.key(), real.salt(), "fake".getBytes(), 1, real.signature());
        DhtNode target = nodes.get(10);

        Map<String, Object> reply = put(target, forged, token(target, real.target()));

        assertThat(KrpcTestClient.type(reply)).isEqualTo("e");
        assertThat(KrpcTestClient.errorCode(reply)).isEqualTo(206);
        assertThat(KrpcTestClient.reply(client.call(target, "get", Map.of("target", real.target()))))
                .doesNotContainKey("v");
    }

    @Test
    void aPutWithoutAValidTokenIsRefused() throws Exception {
        MutableItem item = MutableItem.sign(identity, SALT, "x".getBytes(), 1);

        Map<String, Object> reply = put(nodes.get(4), item, new byte[20]);

        assertThat(KrpcTestClient.type(reply)).isEqualTo("e");
        assertThat(KrpcTestClient.errorCode(reply)).isEqualTo(203);
    }

    @Test
    void aLowerSequenceNumberOverTheWireIsAnsweredWith302() throws Exception {
        DhtNode target = nodes.get(6);
        MutableItem high = MutableItem.sign(identity, SALT, "high".getBytes(), 9);
        MutableItem low = MutableItem.sign(identity, SALT, "low".getBytes(), 2);
        byte[] token = token(target, high.target());
        assertThat(KrpcTestClient.type(put(target, high, token))).isEqualTo("r");

        Map<String, Object> reply = put(target, low, token);

        assertThat(KrpcTestClient.errorCode(reply)).isEqualTo(302);
        Map<String, Object> got = KrpcTestClient.reply(client.call(target, "get", Map.of("target", high.target())));
        assertThat((byte[]) got.get("v")).isEqualTo("high".getBytes());
        assertThat(got.get("seq")).isEqualTo(9L);
    }

    @Test
    void anOversizedValueIsRefusedWith205() throws Exception {
        DhtNode target = nodes.get(8);
        MutableItem big = MutableItem.sign(identity, SALT, new byte[MutableItem.MAX_VALUE + 1], 1);

        Map<String, Object> reply = put(target, big, token(target, big.target()));

        assertThat(KrpcTestClient.errorCode(reply)).isEqualTo(205);
    }

    @Test
    void aGetForAnItemNobodyHoldsAnswersWithNodesAndNoValue() throws Exception {
        Map<String, Object> got = KrpcTestClient.reply(client.call(nodes.get(2), "get",
                Map.of("target", new byte[20])));

        assertThat(got).containsKey("token").containsKey("nodes").doesNotContainKey("v");
        assertThat(nodes.get(NODES - 1).getMutable(identity.nodeId(), SALT)).isEmpty();
    }

    @Test
    void aNodeThatAnswersWithAForgedItemWithAHighSequenceNumberIsNotBelieved() throws Exception {
        MutableItem real = MutableItem.sign(identity, SALT, "real".getBytes(), 3);
        nodes.get(0).putMutable(identity, SALT, "real".getBytes(), 3);
        java.net.DatagramSocket hostile = new java.net.DatagramSocket(0, InetAddress.getLoopbackAddress());
        Thread liar = Thread.ofPlatform().daemon().start(() -> {
            byte[] buffer = new byte[4096];
            while (!hostile.isClosed()) {
                try {
                    java.net.DatagramPacket packet = new java.net.DatagramPacket(buffer, buffer.length);
                    hostile.receive(packet);
                    Map<?, ?> query = (Map<?, ?>) new com.example.jtorrent.parser.BencodeParser(
                            java.util.Arrays.copyOf(buffer, packet.getLength())).parse();
                    Map<String, Object> r = new HashMap<>();
                    r.put("id", real.target());
                    r.put("token", new byte[20]);
                    r.put("v", "evil".getBytes());
                    r.put("k", real.key());
                    r.put("sig", new byte[64]);
                    r.put("seq", 999L);
                    Map<String, Object> reply = new HashMap<>();
                    reply.put("t", query.get("t"));
                    reply.put("y", "r");
                    reply.put("r", r);
                    byte[] out = com.example.jtorrent.parser.BencodeParser.encode(reply);
                    hostile.send(new java.net.DatagramPacket(out, out.length, packet.getSocketAddress()));
                } catch (Exception e) {
                    return;
                }
            }
        });
        try {
            DhtNode reader = nodes.get(NODES - 1);
            reader.addNode(real.target(), new InetSocketAddress(InetAddress.getLoopbackAddress(),
                    hostile.getLocalPort()));

            MutableItem found = reader.getMutable(identity.nodeId(), SALT).orElseThrow();

            assertThat(found.value()).isEqualTo("real".getBytes());
            assertThat(found.seq()).isEqualTo(3);
        } finally {
            hostile.close();
            liar.join(5_000);
        }
    }
}
