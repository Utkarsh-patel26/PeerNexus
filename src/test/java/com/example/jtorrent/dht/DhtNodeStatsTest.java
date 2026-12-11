package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** What a DHT node reports about itself: contacts in the routing table and peers stored for torrents. */
class DhtNodeStatsTest {

    private static DhtSettings settings() {
        return DhtSettings.loopback().requestTimeoutMillis(1000).bootstrapBackoffMillis(10, 10);
    }

    @Test
    @Timeout(30)
    void aFreshNodeKnowsNothingAndABootstrappedOneKnowsItsBootstrapNode() throws Exception {
        try (DhtNode a = new DhtNode(settings()); DhtNode b = new DhtNode(settings())) {
            assertThat(a.stats()).isEqualTo(new DhtNode.Stats(0, 0));

            boolean ok = a.bootstrap(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), b.getPort())));

            assertThat(ok).isTrue();
            assertThat(a.stats().nodes()).isGreaterThanOrEqualTo(1);
        }
    }

    @Test
    @Timeout(30)
    void peersAnnouncedToANodeAreCountedInItsStats() throws Exception {
        try (DhtNode a = new DhtNode(settings()); DhtNode b = new DhtNode(settings())) {
            a.bootstrap(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), b.getPort())));
            byte[] infoHash = new byte[20];
            infoHash[0] = 7;

            a.announcePeer(infoHash, 6881);

            assertThat(b.stats().peers()).as("the announced peer is stored by the node that was asked").isEqualTo(1);
        }
    }
}
