package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.events.DhtStatsEvent;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.TorrentStateChangedEvent;
import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.persistence.DownloadState.DownloadStatus;
import com.example.jtorrent.support.RawWebSocketClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** DHT figures reach the event bus from the 1 s ticker, and state and DHT events reach WebSocket clients. */
class DhtStatsAndStateForwardingTest {

    private static TorrentSession sessionWithDht(DhtNode.Stats stats) {
        TorrentSession s = mock(TorrentSession.class);
        when(s.getDhtStats()).thenReturn(stats);
        return s;
    }

    @Test
    void theTickerPublishesTheDhtTotalsAndTheQueryRateOfTheLastSecond() {
        List<DhtStatsEvent> received = new CopyOnWriteArrayList<>();
        Consumer<DhtStatsEvent> listener = received::add;
        EventBus.getInstance().subscribe(DhtStatsEvent.class, listener);
        try {
            List<TorrentSession> sessions = List.of(sessionWithDht(new DhtNode.Stats(5, 20)),
                    sessionWithDht(new DhtNode.Stats(3, 1)));
            TransferStatsTicker ticker = new TransferStatsTicker(() -> sessions, mock(ScheduledExecutorService.class));

            PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.DHT_QUERIES, 30);
            ticker.tick();
            ticker.tick();

            assertThat(received).hasSize(2);
            assertThat(received.get(0).getNodeCount()).isEqualTo(8);
            assertThat(received.get(0).getPeersInDatabase()).isEqualTo(21);
            assertThat(received.get(0).getQueriesPerSecond()).isEqualTo(30);
            assertThat(received.get(1).getQueriesPerSecond()).as("nothing was queried since the last tick").isZero();
        } finally {
            EventBus.getInstance().unsubscribe(DhtStatsEvent.class, listener);
        }
    }

    @Test
    void noDhtEventIsPublishedWhenNoSessionHasADhtNode() {
        List<DhtStatsEvent> received = new CopyOnWriteArrayList<>();
        Consumer<DhtStatsEvent> listener = received::add;
        EventBus.getInstance().subscribe(DhtStatsEvent.class, listener);
        try {
            List<TorrentSession> sessions = List.of(sessionWithDht(null));

            new TransferStatsTicker(() -> sessions, mock(ScheduledExecutorService.class)).tick();

            assertThat(received).isEmpty();
        } finally {
            EventBus.getInstance().unsubscribe(DhtStatsEvent.class, listener);
        }
    }

    @Test
    @Timeout(60)
    void webSocketClientsGetStateChangesAndDhtStatsAsFrames() throws Exception {
        Config config = new Config();
        config.setWebPort(0);
        config.setWebSocketPort(0);
        WebServer server = new WebServer(config, mock(RestRouter.class), new AuthManager(""), List::of);
        server.setBindAddress("127.0.0.1");
        server.start();
        try (RawWebSocketClient client = new RawWebSocketClient(server.getWebSocketPort(), 10_000)) {
            byte[] hash = new byte[20];
            hash[0] = (byte) 0xab;
            EventBus.getInstance().publish(new TorrentStateChangedEvent(hash, DownloadStatus.DOWNLOADING,
                    DownloadStatus.COMPLETED));
            EventBus.getInstance().publish(new DhtStatsEvent(8, 30, 21));
            EventBus.getInstance().publish(new com.example.jtorrent.events.TorrentAddedEvent(hash, "x", 5));

            List<Map<String, Object>> frames = new CopyOnWriteArrayList<>();
            await().atMost(Duration.ofSeconds(20)).until(() -> {
                frames.add(JsonResponse.parse(client.readTextFrame()));
                return frames.stream().anyMatch(f -> "state".equals(f.get("type")))
                        && frames.stream().anyMatch(f -> "dht".equals(f.get("type")))
                        && frames.stream().anyMatch(f -> "torrent".equals(f.get("type")));
            });

            Map<String, Object> state = frames.stream().filter(f -> "state".equals(f.get("type"))).findFirst().get();
            assertThat(state).containsEntry("hash", "ab" + "00".repeat(19)).containsEntry("oldStatus", "DOWNLOADING")
                    .containsEntry("newStatus", "COMPLETED");
            assertThat(frames.stream().filter(f -> "torrent".equals(f.get("type"))).findFirst().get())
                    .containsEntry("event", "TorrentAddedEvent");
            Map<String, Object> dht = frames.stream().filter(f -> "dht".equals(f.get("type"))).findFirst().get();
            assertThat(dht).containsEntry("nodes", 8L).containsEntry("queriesPerSecond", 30L)
                    .containsEntry("peers", 21L);
        } finally {
            server.stop();
        }
    }
}
