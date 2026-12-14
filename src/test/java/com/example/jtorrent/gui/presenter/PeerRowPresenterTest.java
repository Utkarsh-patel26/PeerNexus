package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.TransferStats;
import com.example.jtorrent.core.UploadHandler;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.scheduler.PeerStats;
import com.example.jtorrent.storage.DiskManager;
import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceState;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PeerRowPresenterTest {

    private final AtomicLong now = new AtomicLong(10_000);
    private UploadHandler handler;
    private final PeerConnection connection = mock(PeerConnection.class);

    private PeerStats statsFor(int port) {
        return new PeerStats("127.0.0.1:" + port, new InetSocketAddress("127.0.0.1", port), now::get);
    }

    @BeforeEach
    void setUp() throws Exception {
        DiskManager disk = mock(DiskManager.class);
        PieceManager pieces = mock(PieceManager.class);
        when(pieces.getPieceCount()).thenReturn(8);
        when(pieces.getPieceState(anyInt())).thenReturn(PieceState.COMPLETE);
        when(disk.readBlock(anyInt(), anyInt(), anyInt()))
                .thenAnswer(inv -> new byte[inv.<Integer>getArgument(2)]);
        handler = new UploadHandler(disk, pieces,
                new TransferStats(mock(Logger.class), "t", now::get), mock(Logger.class));
    }

    @Test
    void peerThatReceivedBytesShowsItsRateAndOthersShowZero() {
        PeerStats receiver = statsFor(7001);
        PeerStats idle1 = statsFor(7002);
        PeerStats idle2 = statsFor(7003);
        InetSocketAddress receiverAddr = new InetSocketAddress("127.0.0.1", 7001);

        // 10 240 bytes inside the 5 s window -> 2 048 B/s -> "2.0 KB/s"
        assertThat(handler.sendPiece(connection, receiverAddr, 0, 0, 5_120, receiver, null)).isTrue();
        assertThat(handler.sendPiece(connection, receiverAddr, 1, 0, 5_120, receiver, null)).isTrue();

        assertThat(PeerRowPresenter.uploadRateText(receiver)).isEqualTo("2.0 KB/s");
        assertThat(PeerRowPresenter.uploadRateText(idle1)).isEqualTo("0 B/s");
        assertThat(PeerRowPresenter.uploadRateText(idle2)).isEqualTo("0 B/s");
    }

    @Test
    void rateFallsBackToZeroOnceTheWindowHasPassed() {
        PeerStats receiver = statsFor(7001);
        handler.sendPiece(connection, new InetSocketAddress("127.0.0.1", 7001), 0, 0, 5_120, receiver, null);

        now.addAndGet(TransferStats.RATE_WINDOW_MS + 1);

        assertThat(PeerRowPresenter.uploadRateText(receiver)).isEqualTo("0 B/s");
        assertThat(receiver.getTotalUploaded()).isEqualTo(5_120);
    }

    @Test
    void ratesAreIndependentPerPeer() {
        PeerStats first = statsFor(7001);
        PeerStats second = statsFor(7002);
        handler.sendPiece(connection, new InetSocketAddress("127.0.0.1", 7001), 0, 0, 5_120, first, null);
        handler.sendPiece(connection, new InetSocketAddress("127.0.0.1", 7002), 0, 0, 10_240, second, null);

        assertThat(PeerRowPresenter.uploadRateText(first)).isEqualTo("1.0 KB/s");
        assertThat(PeerRowPresenter.uploadRateText(second)).isEqualTo("2.0 KB/s");
    }

    @Test
    void formatRateCoversEveryMagnitude() {
        assertThat(PeerRowPresenter.formatRate(0)).isEqualTo("0 B/s");
        assertThat(PeerRowPresenter.formatRate(512)).isEqualTo("512 B/s");
        assertThat(PeerRowPresenter.formatRate(1_536)).isEqualTo("1.5 KB/s");
        assertThat(PeerRowPresenter.formatRate(3L * 1024 * 1024)).isEqualTo("3.00 MB/s");
    }

    @Test
    void theRowSaysHowThePeerIsReached() {
        when(connection.pathKind()).thenReturn(com.example.jtorrent.net.PathKind.RELAY);
        com.example.jtorrent.core.ActivePeer peer = new com.example.jtorrent.core.ActivePeer(new InetSocketAddress("127.0.0.1", 7001), connection, statsFor(7001));

        assertThat(PeerRowPresenter.row(peer).via()).isEqualTo("relay");

        when(connection.pathKind()).thenReturn(com.example.jtorrent.net.PathKind.PUNCHED);
        assertThat(PeerRowPresenter.row(peer).via()).isEqualTo("punched");
    }
}
