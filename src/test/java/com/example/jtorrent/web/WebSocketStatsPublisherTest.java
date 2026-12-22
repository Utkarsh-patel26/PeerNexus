package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.support.RawWebSocketClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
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

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aSlowSubscriberDoesNotDelayAnotherSubscriber() throws Exception {
        WebSocketStatsPublisher publisher = new WebSocketStatsPublisher(0);
        publisher.start();
        try (RawWebSocketClient slow = new RawWebSocketClient(publisher.getPort(), 2_000);
                RawWebSocketClient reading = new RawWebSocketClient(publisher.getPort(), 2_000)) {
            String payload = "a".repeat(70_000);
            for (int i = 0; i < 128 && publisher.clientCount() == 2; i++) {
                String message = i + payload;
                publisher.broadcast(message);
                assertThat(reading.readTextFrame()).isEqualTo(message);
            }
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> publisher.clientCount() == 1);
            publisher.broadcast("still connected");
            assertThat(reading.readTextFrame()).isEqualTo("still connected");
        } finally {
            publisher.stop();
        }
    }

    @Test
    void thePublisherCanRestartAndAcceptNewSubscribers() throws Exception {
        WebSocketStatsPublisher publisher = new WebSocketStatsPublisher(0);
        publisher.start();
        try (RawWebSocketClient first = new RawWebSocketClient(publisher.getPort(), 2_000)) {
            publisher.stop();
            assertThat(publisher.clientCount()).isZero();
            publisher.start();
            try (RawWebSocketClient second = new RawWebSocketClient(publisher.getPort(), 2_000)) {
                publisher.broadcast("new subscription");
                assertThat(second.readTextFrame()).isEqualTo("new subscription");
            }
        } finally {
            publisher.stop();
        }
    }

    @Test
    void aStandardClientReceivesAPongWithTheSamePayload() throws Exception {
        WebSocketStatsPublisher publisher = new WebSocketStatsPublisher(0);
        publisher.start();
        try (HttpClient http = HttpClient.newHttpClient()) {
            var pong = new CompletableFuture<byte[]>();
            WebSocket client = http.newWebSocketBuilder()
                    .buildAsync(URI.create("ws://127.0.0.1:" + publisher.getPort() + "/ws"), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onPong(WebSocket socket, ByteBuffer payload) {
                            byte[] bytes = new byte[payload.remaining()];
                            payload.get(bytes);
                            pong.complete(bytes);
                            return null;
                        }
                    }).get(5, TimeUnit.SECONDS);
            try {
                client.sendPing(ByteBuffer.wrap(new byte[] {1, 2, 3})).get(5, TimeUnit.SECONDS);
                assertThat(pong.get(5, TimeUnit.SECONDS)).containsExactly(1, 2, 3);
            } finally {
                client.abort();
            }
        } finally {
            publisher.stop();
        }
    }
}
