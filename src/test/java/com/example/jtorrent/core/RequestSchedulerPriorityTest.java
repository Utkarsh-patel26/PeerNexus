package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.scheduler.PeerStats;
import com.example.jtorrent.storage.BlockRequestTracker;
import com.example.jtorrent.storage.PieceManager;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** The scheduler asks for the pieces a stream needs before anything else. */
class RequestSchedulerPriorityTest {

    private static final int PIECES = 60;
    private static final int PIECE = 16384;

    private final PieceManager pieceManager = new PieceManager(PIECES, PIECE, (long) PIECES * PIECE);
    private final BlockRequestTracker tracker = new BlockRequestTracker();
    private final PeerConnection connection = mock(PeerConnection.class);
    private final InetSocketAddress address = new InetSocketAddress("127.0.0.1", 6881);
    private final ActivePeer peer = new ActivePeer(address, connection, new PeerStats("p", address));
    private final Logger logger = Logger.getLogger("priority");
    private final RequestScheduler scheduler = new RequestScheduler(tracker, pieceManager,
            new TransferStats(logger, "Download"), logger);

    RequestSchedulerPriorityTest() {
        BitSet all = new BitSet(PIECES);
        all.set(0, PIECES);
        when(connection.isConnected()).thenReturn(true);
        when(connection.peerChoking()).thenReturn(false);
        when(connection.getPeerBitfield()).thenReturn(all);
    }

    private List<Integer> requestedPieces() throws Exception {
        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(connection, org.mockito.Mockito.atLeastOnce()).send(sent.capture());
        List<Integer> pieces = new ArrayList<>();
        for (Message message : sent.getAllValues()) {
            if (message.type() == Message.REQUEST) {
                pieces.add(ByteBuffer.wrap(message.payload()).getInt());
            }
        }
        return pieces;
    }

    private static BitSet bits(int... indexes) {
        BitSet set = new BitSet();
        for (int i : indexes) {
            set.set(i);
        }
        return set;
    }

    @Test
    void aNewPlaybackWindowReleasesOldSlotsAndHoldsBackEarlierPieces() throws Exception {
        pieceManager.setPlaybackWindow(bits(10, 11, 12));
        scheduler.tick(List.of(peer));
        assertThat(requestedPieces()).containsExactly(10, 11, 12);

        BitSet next = bits(45, 46);
        pieceManager.setPlaybackWindow(next);
        assertThat(scheduler.releaseOutside(next)).hasSize(3);
        scheduler.tick(List.of(peer));
        assertThat(requestedPieces()).containsExactly(10, 11, 12, 45, 46);
        assertThat(tracker.getTotalRequestCount()).isEqualTo(2);

        BitSet back = bits(2, 3);
        pieceManager.setPlaybackWindow(back);
        assertThat(scheduler.releaseOutside(back)).hasSize(2);
        scheduler.tick(List.of(peer));
        assertThat(requestedPieces()).endsWith(2, 3);
        pieceManager.setPriorityPieces(new BitSet());
        scheduler.tick(List.of(peer));
        assertThat(tracker.getTotalRequestCount()).isGreaterThan(2);
    }

    @Test
    void thePrioritisedPiecesAreRequestedFirstInOrder() throws Exception {
        pieceManager.setPriorityPieces(bits(57, 58, 59));

        scheduler.tick(List.of(peer));

        List<Integer> requested = requestedPieces();
        assertThat(requested).as("a full pipeline was sent").hasSizeGreaterThan(3);
        assertThat(requested.subList(0, 3)).containsExactly(57, 58, 59);
        assertThat(requested.subList(3, requested.size())).as("then the normal strategy fills the rest")
                .doesNotContain(57, 58, 59).doesNotHaveDuplicates();
    }

    @Test
    void aPriorityPieceTheSchedulerHasAlreadyRequestedIsNotAskedForTwice() throws Exception {
        pieceManager.setPriorityPieces(bits(40));
        scheduler.tick(List.of(peer));

        scheduler.issueMoreRequests(List.of(peer));

        assertThat(requestedPieces().stream().filter(p -> p == 40)).hasSize(1);
    }

    @Test
    void withoutAPriorityTheNormalStrategyStillRequests() throws Exception {
        scheduler.tick(List.of(peer));

        assertThat(requestedPieces()).isNotEmpty().doesNotHaveDuplicates();
    }

    @Test
    void aPriorityPieceThePeerDoesNotHaveIsSkipped() throws Exception {
        BitSet limited = new BitSet(PIECES);
        limited.set(0, 30);
        when(connection.getPeerBitfield()).thenReturn(limited);
        pieceManager.setPriorityPieces(bits(50, 3));

        scheduler.tick(List.of(peer));

        List<Integer> requested = requestedPieces();
        assertThat(requested.get(0)).as("piece 50 is not on this peer").isEqualTo(3);
        assertThat(requested).doesNotContain(50);
        verify(connection, org.mockito.Mockito.atLeastOnce()).send(any());
    }

    @Test
    void aRandomPickOfAPieceThatIsAlreadyFullyRequestedDoesNotEndTheTick() throws Exception {
        // two pieces of one block each; piece 0 was asked from somebody else. Before any piece is complete the
        // strategy picks at random, so over many fresh schedulers the pick lands on piece 0 about half the time.
        for (int round = 0; round < 200; round++) {
            PieceManager pieces = new PieceManager(2, PIECE, 2L * PIECE);
            BlockRequestTracker requests = new BlockRequestTracker();
            requests.addRequest(new com.example.jtorrent.storage.BlockRequest(0, 0, PIECE,
                    new InetSocketAddress("127.0.0.2", 6881)));
            PeerConnection conn = mock(PeerConnection.class);
            BitSet both = new BitSet(2);
            both.set(0, 2);
            when(conn.isConnected()).thenReturn(true);
            when(conn.peerChoking()).thenReturn(false);
            when(conn.getPeerBitfield()).thenReturn(both);
            ActivePeer active = new ActivePeer(address, conn, new PeerStats("p", address));
            RequestScheduler fresh = new RequestScheduler(requests, pieces, new TransferStats(logger, "Download"),
                    logger);

            fresh.tick(List.of(active));

            ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
            verify(conn, org.mockito.Mockito.atLeastOnce()).send(sent.capture());
            assertThat(sent.getAllValues()).as("round " + round + ": piece 1 must be requested")
                    .anyMatch(m -> m.type() == Message.REQUEST && ByteBuffer.wrap(m.payload()).getInt() == 1);
        }
    }
}
