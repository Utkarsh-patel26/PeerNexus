package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.TransferStatsEvent;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.persistence.DownloadState;
import com.example.jtorrent.support.RawWebSocketClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class TransferStatsPublishingTest {

    private static final String RUNNING_HASH = "ab".repeat(20);
    private static final String STOPPED_HASH = "cd".repeat(20);

    private static TorrentSession session(String hex, boolean running, long downloaded, long total,
            long uploaded, long downRate, long upRate, int peers) {
        TorrentSession s = mock(TorrentSession.class);
        TorrentFile torrent = mock(TorrentFile.class);
        DownloadState state = mock(DownloadState.class);
        byte[] hash = new byte[20];
        for (int i = 0; i < 20; i++) {
            hash[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        when(torrent.infoHash()).thenReturn(hash);
        when(torrent.infoHashHex()).thenReturn(hex);
        when(torrent.totalLength()).thenReturn(total);
        when(state.getDownloadedBytes()).thenReturn(downloaded);
        when(s.getTorrentFile()).thenReturn(torrent);
        when(s.getDownloadState()).thenReturn(state);
        when(s.isRunning()).thenReturn(running);
        when(s.getTotalUploadedBytes()).thenReturn(uploaded);
        when(s.getDownloadRateBytesPerSec()).thenReturn(downRate);
        when(s.getUploadRateBytesPerSec()).thenReturn(upRate);
        when(s.getConnectedPeerCount()).thenReturn(peers);
        return s;
    }

    private static List<TorrentSession> twoSessions() {
        return List.of(
                session(RUNNING_HASH, true, 10_000, 40_000, 700, 2_048, 1_024, 3),
                session(STOPPED_HASH, false, 5_000, 40_000, 100, 0, 0, 0));
    }

    @Test
    void tickPublishesOneEventPerRunningTorrentWithRealValues() {
        List<TransferStatsEvent> received = new CopyOnWriteArrayList<>();
        Consumer<TransferStatsEvent> listener = received::add;
        EventBus.getInstance().subscribe(TransferStatsEvent.class, listener);
        try {
            TransferStatsTicker ticker = new TransferStatsTicker(TransferStatsPublishingTest::twoSessions,
                    mock(ScheduledExecutorService.class));

            ticker.tick();

            assertThat(received).hasSize(1);
            TransferStatsEvent event = received.get(0);
            assertThat(event.getDownloadRate()).isEqualTo(2_048);
            assertThat(event.getUploadRate()).isEqualTo(1_024);
            assertThat(event.getDownloadedBytes()).isEqualTo(10_000);
            assertThat(event.getUploadedBytes()).isEqualTo(700);
            assertThat(event.getActivePeers()).isEqualTo(3);
            assertThat(event.getProgress()).isEqualTo(0.25);
            assertThat(event.getInfoHash()[0]).isEqualTo((byte) 0xab);
        } finally {
            EventBus.getInstance().unsubscribe(TransferStatsEvent.class, listener);
        }
    }

    @Test
    void startSchedulesTheTickEveryOneSecond() {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        TransferStatsTicker ticker = new TransferStatsTicker(TransferStatsPublishingTest::twoSessions,
                scheduler);

        ticker.start();

        verify(scheduler).scheduleAtFixedRate(org.mockito.ArgumentMatchers.any(Runnable.class), anyLong(),
                eq(1L), eq(TimeUnit.SECONDS));
    }

    @Test
    @Timeout(60)
    void webSocketClientReceivesStatsFramesWithRealValues() throws Exception {
        Config config = new Config();
        config.setWebPort(0);
        config.setWebSocketPort(0);
        WebServer server = new WebServer(config, mock(RestRouter.class), new AuthManager(""),
                TransferStatsPublishingTest::twoSessions);
        server.setBindAddress("127.0.0.1");
        server.start();
        try (RawWebSocketClient client = new RawWebSocketClient(server.getWebSocketPort(), 10_000)) {
            List<Map<String, Object>> stats = new ArrayList<>();
            await().atMost(Duration.ofSeconds(20)).until(() -> {
                Map<String, Object> frame = JsonResponse.parse(client.readTextFrame());
                if ("stats".equals(frame.get("type"))) {
                    stats.add(frame);
                }
                return stats.size() >= 2;
            });

            for (Map<String, Object> frame : stats) {
                assertThat(frame.get("hash")).isEqualTo(RUNNING_HASH);
                assertThat(frame.get("downloadRate")).isEqualTo(2_048L);
                assertThat(frame.get("uploadRate")).isEqualTo(1_024L);
                assertThat(frame.get("downloaded")).isEqualTo(10_000L);
                assertThat(frame.get("uploaded")).isEqualTo(700L);
                assertThat(frame.get("peers")).isEqualTo(3L);
                assertThat(frame.get("progress")).isEqualTo(0.25);
            }
        } finally {
            server.stop();
        }
    }
}
