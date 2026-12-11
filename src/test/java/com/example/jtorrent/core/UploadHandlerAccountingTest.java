package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.storage.DiskManager;
import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceState;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class UploadHandlerAccountingTest {

    @Test
    void totalUploadedEqualsBytesOfBlocksActuallySent() throws Exception {
        DiskManager disk = mock(DiskManager.class);
        PieceManager pieces = mock(PieceManager.class);
        PeerConnection peer = mock(PeerConnection.class);
        when(pieces.getPieceCount()).thenReturn(4);
        when(pieces.getPieceState(anyInt())).thenReturn(PieceState.COMPLETE);
        when(disk.readBlock(anyInt(), anyInt(), anyInt()))
                .thenAnswer(inv -> new byte[inv.<Integer>getArgument(2)]);

        AtomicLong now = new AtomicLong(5_000);
        TransferStats stats = new TransferStats(mock(Logger.class), "up", now::get);
        UploadHandler handler = new UploadHandler(disk, pieces, stats, mock(Logger.class));
        InetSocketAddress addr = new InetSocketAddress("127.0.0.1", 6881);

        assertThat(handler.sendPiece(peer, addr, 0, 0, 16_384, null, null)).isTrue();
        assertThat(handler.sendPiece(peer, addr, 1, 16_384, 16_384, null, null)).isTrue();
        assertThat(handler.sendPiece(peer, addr, 2, 0, 1_000, null, null)).isTrue();

        long expected = 16_384 + 16_384 + 1_000;
        assertThat(stats.getUploadedBytes()).isEqualTo(expected);
        assertThat(stats.getUploadRateBytesPerSec())
                .isEqualTo(expected / (TransferStats.RATE_WINDOW_MS / 1000));
    }
}
