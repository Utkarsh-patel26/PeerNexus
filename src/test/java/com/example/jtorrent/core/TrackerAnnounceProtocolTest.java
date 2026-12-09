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
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeUdpTracker;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Drives the real HTTP and UDP tracker clients against loopback fakes and checks the full
 * announce sequence and the uploaded figure.
 */
class TrackerAnnounceProtocolTest {

    private static final long TOTAL = 49_152;
    private static final long SERVED = 16_384 + 4_096;

    private final AtomicLong now = new AtomicLong(2_000_000);
    private final TransferStats stats = new TransferStats(mock(Logger.class), "up", now::get);
    private long downloaded = 0;

    private TrackerAnnouncer announcerReading() {
        return new TrackerAnnouncer(new byte[20], "-PN0100-123456789012".getBytes(), () -> 6881,
                () -> new TrackerAnnouncer.Totals(stats.getUploadedBytes(), downloaded, TOTAL - downloaded),
                now::get, TrackerAnnouncer.defaultTransport());
    }

    /** Serves real blocks through UploadHandler so the uploaded figure is what a peer received. */
    private void serveBytesToAPeer() throws Exception {
        DiskManager disk = mock(DiskManager.class);
        PieceManager pieces = mock(PieceManager.class);
        when(pieces.getPieceCount()).thenReturn(3);
        when(pieces.getPieceState(anyInt())).thenReturn(PieceState.COMPLETE);
        when(disk.readBlock(anyInt(), anyInt(), anyInt()))
                .thenAnswer(inv -> new byte[inv.<Integer>getArgument(2)]);
        UploadHandler handler = new UploadHandler(disk, pieces, stats, mock(Logger.class));
        InetSocketAddress peer = new InetSocketAddress("127.0.0.1", 50_000);
        assertThat(handler.sendPiece(mock(PeerConnection.class), peer, 0, 0, 16_384, null, null)).isTrue();
        assertThat(handler.sendPiece(mock(PeerConnection.class), peer, 1, 0, 4_096, null, null)).isTrue();
    }

    @Test
    @Timeout(30)
    void httpTrackerSeesStartedThenNoEventThenCompletedThenStopped() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TrackerAnnouncer announcer = announcerReading();
            String url = tracker.announceUrl();

            announcer.announce(url, false, false);
            serveBytesToAPeer();
            now.addAndGet(1_800_000);
            downloaded = 10_000;
            announcer.announce(url, false, false);
            downloaded = TOTAL;
            announcer.announceCompleted(List.of(url));
            announcer.announceStopped(List.of(url));

            assertThat(tracker.events()).containsExactly("started", "", "completed", "stopped");
            assertThat(tracker.announces()).extracting(FakeHttpTracker.Announce::uploaded)
                    .containsExactly(0L, SERVED, SERVED, SERVED);
            assertThat(tracker.announces()).extracting(FakeHttpTracker.Announce::downloaded)
                    .containsExactly(0L, 10_000L, TOTAL, TOTAL);
            assertThat(tracker.announces()).extracting(FakeHttpTracker.Announce::left)
                    .containsExactly(TOTAL, TOTAL - 10_000, 0L, 0L);
        }
    }

    @Test
    @Timeout(30)
    void udpTrackerSeesStartedThenNoEventThenCompletedThenStopped() throws Exception {
        try (FakeUdpTracker tracker = new FakeUdpTracker().withInterval(1800)) {
            TrackerAnnouncer announcer = announcerReading();
            String url = tracker.announceUrl();

            announcer.announce(url, false, false);
            serveBytesToAPeer();
            now.addAndGet(1_800_000);
            downloaded = 10_000;
            announcer.announce(url, false, false);
            downloaded = TOTAL;
            announcer.announceCompleted(List.of(url));
            announcer.announceStopped(List.of(url));

            assertThat(tracker.events()).containsExactly("started", "", "completed", "stopped");
            assertThat(tracker.announces()).extracting(FakeUdpTracker.Announce::uploaded)
                    .containsExactly(0L, SERVED, SERVED, SERVED);
            assertThat(tracker.announces()).extracting(FakeUdpTracker.Announce::downloaded)
                    .containsExactly(0L, 10_000L, TOTAL, TOTAL);
            assertThat(tracker.announces()).extracting(FakeUdpTracker.Announce::left)
                    .containsExactly(TOTAL, TOTAL - 10_000, 0L, 0L);
        }
    }

    @Test
    @Timeout(30)
    void announcerHonoursTheIntervalAndMinIntervalSentByAnHttpTracker() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(600).withMinInterval(90)) {
            TrackerAnnouncer announcer = announcerReading();
            String url = tracker.announceUrl();

            announcer.announce(url, false, false);
            now.addAndGet(89_000);
            assertThat(announcer.announce(url, true, false).announced()).as("before min interval").isFalse();
            now.addAndGet(1_000);
            assertThat(announcer.announce(url, true, false).announced()).as("after min interval").isTrue();
            now.addAndGet(599_000);
            assertThat(announcer.announce(url, false, false).announced()).as("before interval").isFalse();
            now.addAndGet(1_000);
            assertThat(announcer.announce(url, false, false).announced()).as("after interval").isTrue();

            assertThat(tracker.events()).containsExactly("started", "", "");
        }
    }
}
