package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.storage.DiskManager;
import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceState;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class UploadHandlerAccountingTest {

    @Test
    void totalUploadedEqualsBytesOfBlocksActuallySent() throws Exception {
        DiskManager disk = mock(DiskManager.class);
        PieceManager pieces = mock(PieceManager.class);
        PeerConnection peer = mock(PeerConnection.class);
        when(pieces.getPieceCount()).thenReturn(4);
        when(pieces.getPieceLength(anyInt())).thenReturn(32768);
        when(pieces.getPieceState(anyInt())).thenReturn(PieceState.COMPLETE);
        AtomicLong now = new AtomicLong(5_000);
        TransferStats stats = new TransferStats(mock(Logger.class), "up", now::get);
        UploadHandler handler = new UploadHandler(disk, pieces, stats, mock(Logger.class));
        InetSocketAddress addr = new InetSocketAddress("127.0.0.1", 6881);

        assertThat(handler.sendPiece(peer, addr, 0, 0, 16_384, null, null)).isTrue();
        assertThat(handler.sendPiece(peer, addr, 1, 16_384, 16_384, null, null)).isTrue();
        assertThat(handler.sendPiece(peer, addr, 2, 0, 1_000, null, null)).isTrue();

        assertThat(handler.sendPiece(peer, addr, 0, 32767, 2, null, null)).isFalse();
        assertThat(handler.sendPiece(peer, addr, 0, -1, 1, null, null)).isFalse();
        assertThat(handler.sendPiece(peer, addr, 0, 0, 16385, null, null)).isFalse();
        verify(disk, org.mockito.Mockito.times(3)).readBlockFully(anyInt(), anyInt(), any(byte[].class), anyInt(),
                anyInt());

        long expected = 16_384 + 16_384 + 1_000;
        assertThat(stats.getUploadedBytes()).isEqualTo(expected);
        assertThat(stats.getUploadRateBytesPerSec())
                .isEqualTo(expected / (TransferStats.RATE_WINDOW_MS / 1000));
    }

    @Test
    void servesCrossFileBlocksAndDoesNotSendAfterTruncation(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("first"), new byte[] {1, 2, 3});
        Files.write(dir.resolve("last"), new byte[] {4, 5, 6});
        var files = List.of(new FileEntry("first", 3), new FileEntry("empty", 0), new FileEntry("last", 3));
        try (DiskManager disk = new DiskManager(dir, files, 6, 1, 6)) {
            PieceManager pieces = mock(PieceManager.class);
            when(pieces.getPieceCount()).thenReturn(1);
            when(pieces.getPieceLength(0)).thenReturn(6);
            when(pieces.getPieceState(0)).thenReturn(PieceState.COMPLETE);
            PeerConnection peer = mock(PeerConnection.class);
            TransferStats stats = new TransferStats(mock(Logger.class), "up");
            UploadHandler handler = new UploadHandler(disk, pieces, stats, mock(Logger.class));
            InetSocketAddress address = new InetSocketAddress("127.0.0.1", 6881);

            assertThat(handler.sendPiece(peer, address, 0, 1, 4, null, null)).isTrue();
            Files.write(dir.resolve("last"), new byte[] {4});
            assertThat(handler.sendPiece(peer, address, 0, 1, 4, null, null)).isFalse();

            ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
            verify(peer).send(sent.capture());
            assertThat(sent.getValue().serialize()).isEqualTo(Message.piece(0, 1, new byte[] {2, 3, 4, 5}).serialize());
            assertThat(stats.getUploadedBytes()).isEqualTo(4);
            assertThat(disk.readBlock(0, 1, 4)).containsExactly(2, 3, 4, 0);
        }
    }
}
