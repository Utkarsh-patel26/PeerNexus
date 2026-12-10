package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.parser.BencodeParser;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class DhtKrpcErrorTest {

    /** Answers the first query it receives with a KRPC error. */
    private static Thread answerWithError(DatagramSocket fake, long code, String message) {
        Thread thread = new Thread(() -> {
            try {
                byte[] buffer = new byte[2048];
                DatagramPacket in = new DatagramPacket(buffer, buffer.length);
                fake.receive(in);
                byte[] data = java.util.Arrays.copyOf(buffer, in.getLength());
                @SuppressWarnings("unchecked")
                Map<String, Object> query = (Map<String, Object>) new BencodeParser(data).parse();
                Map<String, Object> reply = new HashMap<>();
                reply.put("t", query.get("t"));
                reply.put("y", "e");
                reply.put("e", List.of(code, message));
                byte[] out = BencodeParser.encode(reply);
                fake.send(new DatagramPacket(out, out.length, in.getSocketAddress()));
            } catch (Exception e) {
                // the test fails on the missing reply
            }
        }, "fake-krpc-node");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    @Test
    @Timeout(20)
    void errorReplyFailsTheCallerWithTheRemoteCodeInsteadOfTimingOut() throws Exception {
        try (DatagramSocket fake = new DatagramSocket(0, InetAddress.getLoopbackAddress());
                DhtNode node = new DhtNode(DhtSettings.loopback().requestTimeoutMillis(10_000))) {
            answerWithError(fake, 201, "Generic Error");
            long start = System.nanoTime();

            assertThatThrownBy(() -> node.queryNode(
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), fake.getLocalPort()),
                    "get_peers", Map.of("info_hash", new byte[20])).get())
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(KrpcException.class)
                    .satisfies(e -> {
                        KrpcException krpc = (KrpcException) e.getCause();
                        assertThat(krpc.getCode()).isEqualTo(201);
                        assertThat(krpc.getMessage()).contains("Generic Error");
                    });

            assertThat((System.nanoTime() - start) / 1_000_000).as("failed on the reply, not on the timeout")
                    .isLessThan(3_000);
        }
    }

    @Test
    @Timeout(20)
    void pingTreatsAnErrorReplyAsNotAnswered() throws Exception {
        try (DatagramSocket fake = new DatagramSocket(0, InetAddress.getLoopbackAddress());
                DhtNode node = new DhtNode(DhtSettings.loopback().requestTimeoutMillis(10_000))) {
            answerWithError(fake, 204, "Method Unknown");
            long start = System.nanoTime();

            boolean answered = node.ping(new InetSocketAddress(InetAddress.getLoopbackAddress(), fake.getLocalPort()));

            assertThat(answered).isFalse();
            assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(3_000);
        }
    }
}
