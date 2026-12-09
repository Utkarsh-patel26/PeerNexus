package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.persistence.DownloadState;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JSON contract of GET /api/stats: every field, with real sums. */
class StatsControllerContractTest {

    private static TorrentSession session(boolean running, boolean complete, long downloaded,
            long uploaded, long downRate, long upRate, int peers) {
        TorrentSession s = mock(TorrentSession.class);
        DownloadState state = mock(DownloadState.class);
        when(state.getDownloadedBytes()).thenReturn(downloaded);
        when(s.getDownloadState()).thenReturn(state);
        when(s.isRunning()).thenReturn(running);
        when(s.isComplete()).thenReturn(complete);
        when(s.getTotalUploadedBytes()).thenReturn(uploaded);
        when(s.getDownloadRateBytesPerSec()).thenReturn(downRate);
        when(s.getUploadRateBytesPerSec()).thenReturn(upRate);
        when(s.getConnectedPeerCount()).thenReturn(peers);
        return s;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> statsFor(List<TorrentSession> sessions) {
        TorrentSessionManager manager = mock(TorrentSessionManager.class);
        when(manager.getAllSessions()).thenReturn(sessions);
        when(manager.getDownloadDirectory()).thenReturn(System.getProperty("java.io.tmpdir"));
        Map<String, Object> envelope = JsonResponse.parse(new StatsController(manager).getStats());
        assertThat(envelope.get("success")).isEqualTo(true);
        return JsonResponse.parse((String) envelope.get("data"));
    }

    @Test
    void everyFieldIsPresentAndTheSumsAreReal() {
        Map<String, Object> data = statsFor(List.of(
                session(true, false, 1_000, 500, 100, 40, 2),
                session(true, true, 3_000, 1_500, 200, 60, 3),
                session(false, false, 500, 0, 0, 0, 0)));

        assertThat(data.keySet()).containsExactlyInAnyOrder("totalTorrents", "activeTorrents",
                "seedingTorrents", "totalDownloaded", "totalUploaded", "downloadRate", "uploadRate",
                "totalPeers", "shareRatio", "uptime", "memoryUsed", "memoryMax", "freeSpace");
        assertThat(data.get("totalTorrents")).isEqualTo(3L);
        assertThat(data.get("activeTorrents")).isEqualTo(1L);
        assertThat(data.get("seedingTorrents")).isEqualTo(1L);
        assertThat(data.get("totalDownloaded")).isEqualTo(4_500L);
        assertThat(data.get("totalUploaded")).isEqualTo(2_000L);
        assertThat(data.get("downloadRate")).isEqualTo(300L);
        assertThat(data.get("uploadRate")).isEqualTo(100L);
        assertThat(data.get("totalPeers")).isEqualTo(5L);
        assertThat((Double) data.get("shareRatio")).isEqualTo(0.44);
        assertThat((Long) data.get("uptime")).isGreaterThanOrEqualTo(0L);
        assertThat((Long) data.get("memoryUsed")).isPositive();
        assertThat((Long) data.get("memoryMax")).isPositive();
        assertThat((Long) data.get("freeSpace")).isPositive();
    }

    @Test
    void shareRatioIsZeroWhenNothingWasDownloaded() {
        Map<String, Object> data = statsFor(List.of(session(true, false, 0, 800, 0, 10, 1)));

        assertThat(data.get("totalUploaded")).isEqualTo(800L);
        assertThat(data.get("shareRatio")).isIn(0L, 0.0);
    }
}
