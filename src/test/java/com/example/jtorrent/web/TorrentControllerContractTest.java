package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.persistence.DownloadState;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JSON contract of GET /api/torrents. */
class TorrentControllerContractTest {

    @Test
    void everyFieldCarriesTheLiveFigures() {
        TorrentSession session = mock(TorrentSession.class);
        TorrentFile torrent = mock(TorrentFile.class);
        DownloadState state = mock(DownloadState.class);
        when(torrent.totalLength()).thenReturn(40_000L);
        when(torrent.infoHashHex()).thenReturn("ab".repeat(20));
        when(state.getDownloadedBytes()).thenReturn(10_000L);
        when(state.getUploadedBytes()).thenReturn(0L);
        when(session.getTorrentFile()).thenReturn(torrent);
        when(session.getDownloadState()).thenReturn(state);
        when(session.getName()).thenReturn("payload.bin");
        when(session.isRunning()).thenReturn(true);
        when(session.isComplete()).thenReturn(false);
        when(session.getDownloadRateBytesPerSec()).thenReturn(2_048L);
        when(session.getUploadRateBytesPerSec()).thenReturn(1_024L);
        when(session.getTotalUploadedBytes()).thenReturn(700L);
        when(session.getConnectedPeerCount()).thenReturn(4);
        TorrentSessionManager manager = mock(TorrentSessionManager.class);
        when(manager.getAllSessions()).thenReturn(List.of(session));

        Map<String, Object> envelope = JsonResponse.parse(new TorrentController(manager).list());
        String array = (String) envelope.get("data");
        Map<String, Object> row = JsonResponse.parse(array.substring(1, array.length() - 1));

        assertThat(row.keySet()).containsExactlyInAnyOrder("hash", "name", "size", "downloaded",
                "uploaded", "downloadRate", "uploadRate", "progress", "state", "peers");
        assertThat(row.get("hash")).isEqualTo("ab".repeat(20));
        assertThat(row.get("name")).isEqualTo("payload.bin");
        assertThat(row.get("size")).isEqualTo(40_000L);
        assertThat(row.get("downloaded")).isEqualTo(10_000L);
        assertThat(row.get("uploaded")).isEqualTo(700L);
        assertThat(row.get("downloadRate")).isEqualTo(2_048L);
        assertThat(row.get("uploadRate")).isEqualTo(1_024L);
        assertThat(row.get("progress")).isEqualTo(0.25);
        assertThat(row.get("state")).isEqualTo("DOWNLOADING");
        assertThat(row.get("peers")).isEqualTo(4L);
    }
}
