package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.scheduler.PeerStats;
import com.example.jtorrent.storage.BlockRequest;
import com.example.jtorrent.storage.BlockRequestTracker;
import com.example.jtorrent.storage.PieceManager;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** The request queue size and the piece (request) timeout of the settings dialog are what the scheduler uses. */
@org.junit.jupiter.api.Timeout(value = 90, threadMode = org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD)
class RequestSchedulerSettingsTest {

    private static final int PIECES = 60;
    private static final int PIECE = 16384;

    private final PieceManager pieceManager = new PieceManager(PIECES, PIECE, (long) PIECES * PIECE);
    private final InetSocketAddress address = new InetSocketAddress("127.0.0.1", 6881);
    private final PeerConnection connection = mock(PeerConnection.class);
    private final ActivePeer peer = new ActivePeer(address, connection, new PeerStats("p", address));
    private final Logger logger = Logger.getLogger("settings");

    RequestSchedulerSettingsTest() {
        BitSet all = new BitSet(PIECES);
        all.set(0, PIECES);
        when(connection.isConnected()).thenReturn(true);
        when(connection.peerChoking()).thenReturn(false);
        when(connection.getPeerBitfield()).thenReturn(all);
        // the normal strategy may pick the same piece twice; priority pieces are handed out one per request
        pieceManager.setPriorityPieces(all);
    }

    private int requestsSent() throws Exception {
        org.mockito.ArgumentCaptor<Message> sent = org.mockito.ArgumentCaptor.forClass(Message.class);
        verify(connection, Mockito.atLeast(0)).send(sent.capture());
        return (int) sent.getAllValues().stream().filter(m -> m.type() == Message.REQUEST).count();
    }

    @Test
    void thePerPeerQueueHoldsExactlyTheConfiguredNumberOfRequests() throws Exception {
        BlockRequestTracker tracker = new BlockRequestTracker();
        AtomicInteger queue = new AtomicInteger(3);
        RequestScheduler scheduler = new RequestScheduler(tracker, pieceManager,
                new TransferStats(logger, "Download"), logger, queue::get);

        scheduler.tick(List.of(peer));

        assertThat(tracker.getRequestCount(address)).isEqualTo(3);
        assertThat(requestsSent()).isEqualTo(3);

        queue.set(8); // changed in the settings dialog while the download runs
        scheduler.tick(List.of(peer));

        assertThat(tracker.getRequestCount(address)).isEqualTo(8);
    }

    @Test
    void theDefaultQueueIsFifteen() throws Exception {
        BlockRequestTracker tracker = new BlockRequestTracker();
        RequestScheduler scheduler = new RequestScheduler(tracker, pieceManager,
                new TransferStats(logger, "Download"), logger);

        scheduler.tick(List.of(peer));

        assertThat(tracker.getRequestCount(address)).isEqualTo(15);
    }

    @Test
    void aRequestBecomesStaleAfterTheConfiguredPieceTimeoutNotBefore() {
        BlockRequestTracker quick = new BlockRequestTracker(150);
        BlockRequestTracker defaulted = new BlockRequestTracker();
        quick.addRequest(new BlockRequest(0, 0, PIECE, address));
        defaulted.addRequest(new BlockRequest(0, 0, PIECE, address));

        assertThat(quick.getStaleRequests()).as("fresh").isEmpty();
        await().atMost(Duration.ofSeconds(10)).until(() -> !quick.getStaleRequests().isEmpty());
        assertThat(defaulted.getStaleRequests()).as("the 15 s default has not elapsed").isEmpty();
    }
}
