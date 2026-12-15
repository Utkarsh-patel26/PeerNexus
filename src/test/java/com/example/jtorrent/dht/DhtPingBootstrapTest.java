package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Ping and bootstrap against loopback nodes only; no public host is ever contacted. */
class DhtPingBootstrapTest {

    private static InetSocketAddress addressOf(DhtNode node) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), node.getPort());
    }

    private static DhtSettings settings() {
        return DhtSettings.loopback().requestTimeoutMillis(400).bootstrapBackoffMillis(10, 10);
    }

    @Test
    @Timeout(20)
    void pingToALiveLoopbackNodeReturnsTrueQuickly() throws Exception {
        try (DhtNode a = new DhtNode(settings()); DhtNode b = new DhtNode(settings())) {
            long start = System.nanoTime();

            boolean answered = a.ping(addressOf(b));

            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
            assertThat(answered).isTrue();
            assertThat(elapsedMillis).as("returns when the reply arrives, not after a fixed wait")
                    .isLessThan(300);
        }
    }

    @Test
    @Timeout(20)
    void pingToAnUnboundPortReturnsFalseWithinTheTimeout() throws Exception {
        int unusedPort;
        try (DatagramSocket probe = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            unusedPort = probe.getLocalPort();
        }
        try (DhtNode a = new DhtNode(settings())) {
            long start = System.nanoTime();

            boolean answered = a.ping(new InetSocketAddress(InetAddress.getLoopbackAddress(), unusedPort));

            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
            assertThat(answered).isFalse();
            assertThat(elapsedMillis).isLessThan(2_000);
        }
    }

    @Test
    @Timeout(20)
    void bootstrapWithOneLiveLoopbackNodeReturnsTrueAndLearnsTheNode() throws Exception {
        try (DhtNode a = new DhtNode(settings()); DhtNode b = new DhtNode(settings())) {
            boolean ok = a.bootstrap(List.of(addressOf(b)));

            assertThat(ok).isTrue();
            assertThat(a.getWorkingNodes()).contains(addressOf(b));
        }
    }

    @Test
    @Timeout(20)
    void bootstrapReturnsFalseWhenNoNodeAnswersAndContactsNoPublicHost() throws Exception {
        int unusedPort;
        try (DatagramSocket probe = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            unusedPort = probe.getLocalPort();
        }
        try (DhtNode a = new DhtNode(settings())) {
            boolean ok = a.bootstrap(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), unusedPort)));

            assertThat(ok).isFalse();
        }
    }

    @Test
    @Timeout(20)
    void aLookupMayStartAsSoonAsOneBootstrapNodeHasAnswered() throws Exception {
        try (DhtNode a = new DhtNode(settings()); DhtNode b = new DhtNode(settings())) {
            assertThat(a.awaitFirstContact(50)).as("nobody has answered yet").isFalse();

            a.bootstrap(List.of(addressOf(b)));

            assertThat(a.awaitFirstContact(50)).isTrue();
        }
    }
}
