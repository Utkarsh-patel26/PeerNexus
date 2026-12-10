package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A full bucket pings its least recently seen contact over the wire before replacing it. */
@Timeout(30)
class DhtEvictionTest {

    private static InetSocketAddress loopback(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }

    private static byte[] idInBucket(byte[] own, int bucket, int n) {
        return RoutingTable.randomIdInBucket(own, bucket, new Random(n));
    }

    @Test
    void aDeadOldestContactIsReplacedByTheNewcomerAfterTheOldestFailedToAnswerAPing() throws Exception {
        try (DhtNode node = new DhtNode(DhtSettings.loopback().requestTimeoutMillis(300)
                .random(new Random(4)))) {
            int bucket = 120;
            int unusedPort;
            try (DatagramSocket probe = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
                unusedPort = probe.getLocalPort();
            }
            // the oldest contact lives at a port nobody listens on
            node.addNode(idInBucket(node.getNodeId(), bucket, 1), loopback(unusedPort));
            for (int n = 2; n <= 8; n++) {
                node.addNode(idInBucket(node.getNodeId(), bucket, n), loopback(30_000 + n));
            }
            assertThat(node.getWorkingNodes()).hasSize(8);

            node.addNode(idInBucket(node.getNodeId(), bucket, 9), loopback(30_009));

            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(node.getWorkingNodes()).contains(loopback(30_009)).doesNotContain(loopback(unusedPort));
                assertThat(node.getWorkingNodes()).hasSize(8);
            });
        }
    }
}
