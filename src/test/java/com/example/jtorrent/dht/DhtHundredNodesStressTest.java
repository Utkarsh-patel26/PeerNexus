package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A hundred real nodes on loopback joined in a chain: lookups from the far end still find what the first announced. */
@Timeout(600)
class DhtHundredNodesStressTest {

    private static final int NODES = 100;
    private static final int HASHES = 5;

    private final List<DhtNode> nodes = new ArrayList<>();

    @AfterEach
    void tearDown() {
        nodes.forEach(DhtNode::close);
    }

    @Test
    void everyPeerAnnouncedAtOneEndIsFoundFromTheOtherEndOfAHundredNodeNetwork() throws Exception {
        for (int i = 0; i < NODES; i++) {
            DhtNode node = new DhtNode(DhtSettings.loopback().random(new Random(5_000 + i))
                    .requestTimeoutMillis(1_500).bootstrapBackoffMillis(10));
            nodes.add(node);
            if (i > 0) {
                assertThat(node.bootstrap(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(),
                        nodes.get(i - 1).getPort())))).as("node %d joins", i).isTrue();
            }
        }
        DhtNode announcer = nodes.get(0);
        DhtNode finder = nodes.get(NODES - 1);
        Random random = new Random(99);
        int found = 0;
        for (int n = 0; n < HASHES; n++) {
            byte[] hash = new byte[20];
            random.nextBytes(hash);
            int port = 40_000 + n;
            announcer.announcePeer(hash, port);
            List<InetSocketAddress> peers = finder.getPeers(hash);
            assertThat(peers).as("peers of hash %d", n)
                    .contains(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            found++;
        }
        assertThat(found).isEqualTo(HASHES);
    }
}
