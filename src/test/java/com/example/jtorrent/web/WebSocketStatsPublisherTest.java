package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.support.RawWebSocketClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class WebSocketStatsPublisherTest {

    @Test
    void aMessageBroadcastTheMomentTheHandshakeIsAnsweredReachesTheClient() throws Exception {
        WebSocketStatsPublisher publisher = new WebSocketStatsPublisher(0);
        publisher.start();
        try {
            for (int i = 0; i < 300; i++) {
                try (RawWebSocketClient client = new RawWebSocketClient(publisher.getPort(), 2_000)) {
                    publisher.broadcast("{\"n\":" + i + "}");
                    assertThat(client.readTextFrame()).as("connection %d", i).isEqualTo("{\"n\":" + i + "}");
                }
            }
        } finally {
            publisher.stop();
        }
    }
    @Test
    void aLinkOpenedFromOutsideReachesEveryClientAndTheCountSaysWhetherAnyoneIsListening() throws Exception {
        WebSocketStatsPublisher publisher = new WebSocketStatsPublisher(0);
        publisher.start();
        try {
            assertThat(publisher.clientCount()).isZero();
            try (RawWebSocketClient client = new RawWebSocketClient(publisher.getPort(), 2_000)) {
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10))
                        .until(() -> publisher.clientCount() == 1);

                publisher.announceLink("magnet:?xt=urn:btih:" + "ab".repeat(20) + "&dn=A \"quoted\" name");

                assertThat(client.readTextFrame()).isEqualTo("{\"type\":\"link\",\"link\":\"magnet:?xt=urn:btih:"
                        + "ab".repeat(20) + "&dn=A \\\"quoted\\\" name\"}");
            }
        } finally {
            publisher.stop();
        }
    }
}
