package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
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
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * Choosing the next block must not cost a search of every piece, and a piece whose blocks are all asked for must not be
 * chosen again: when it was, a peer was left with nothing to do and the scheduler spent its time choosing the same piece.
 */
class RequestSchedulerSelectionCostTest {

    private static final int PIECES = 5000;
    private static final int PIECE = 65536; // 4 blocks of 16 KiB

    private static final class Fixture {
        final PieceManager pieceManager = spy(new PieceManager(PIECES, PIECE, (long) PIECES * PIECE));
        final PeerConnection connection = mock(PeerConnection.class);
        final InetSocketAddress address = new InetSocketAddress("127.0.0.1", 6881);
        final RequestScheduler scheduler;
        final ActivePeer peer;

        Fixture(int queue) throws Exception {
            this(queue, 1000);
        }

        Fixture(int queue, int trackerLimit) throws Exception {
            BitSet all = new BitSet(PIECES);
            all.set(0, PIECES);
            when(connection.isConnected()).thenReturn(true);
            when(connection.peerChoking()).thenReturn(false);
            when(connection.getPeerBitfield()).thenReturn(all);
            Logger logger = Logger.getLogger("selection");
            BlockRequestTracker tracker = new BlockRequestTracker();
            tracker.setLimits(trackerLimit, trackerLimit);
            scheduler = new RequestScheduler(tracker, pieceManager,
                    new TransferStats(logger, "Download"), logger, () -> queue);
            peer = new ActivePeer(address, connection, new PeerStats("p", address));
        }

        List<Message> requests() throws Exception {
            ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
            verify(connection, Mockito.atLeast(0)).send(sent.capture());
            return sent.getAllValues().stream().filter(m -> m.type() == Message.REQUEST).toList();
        }

        long selections() {
            return Mockito.mockingDetails(pieceManager).getInvocations().stream()
                    .filter(invocation -> invocation.getMethod().getName().equals("selectPiece")).count();
        }
    }

    @Test
    void aPeerWithALongQueueIsKeptBusyOnNewPiecesWhenTheFirstOnesAreAllAskedFor() throws Exception {
        Fixture fixture = new Fixture(100);

        fixture.scheduler.tick(List.of(fixture.peer));

        List<Message> requests = fixture.requests();
        Set<Integer> pieces = new HashSet<>();
        requests.forEach(request -> pieces.add(ByteBuffer.wrap(request.payload()).getInt()));
        assertThat(requests.size()).as("requests issued for a queue of 100").isEqualTo(100);
        Set<Long> blocks = new HashSet<>();
        requests.forEach(request -> {
            ByteBuffer b = ByteBuffer.wrap(request.payload());
            blocks.add(((long) b.getInt() << 32) | b.getInt());
        });
        assertThat(blocks).as("distinct blocks asked for (pieces %s)", pieces).hasSize(100);
    }

    @Test
    void eachRequestCostsAboutOneChoiceOfAPieceNotThirtyTwo() throws Exception {
        Fixture fixture = new Fixture(100);

        fixture.scheduler.tick(List.of(fixture.peer));

        assertThat(fixture.requests()).hasSize(100);
        assertThat(fixture.selections()).as("piece choices for 100 requests (25 pieces started)")
                .isLessThanOrEqualTo(30);
    }

    @Test
    void aRequestTheTrackerRefusedIsNotSentAnyway() throws Exception {
        Fixture fixture = new Fixture(100, 10);

        fixture.scheduler.tick(List.of(fixture.peer));

        List<Message> requests = fixture.requests();
        Set<String> blocks = new HashSet<>();
        requests.forEach(request -> {
            ByteBuffer b = ByteBuffer.wrap(request.payload());
            blocks.add(b.getInt() + ":" + b.getInt());
        });
        assertThat(requests).as("requests sent with a limit of 10 outstanding").hasSize(10);
        assertThat(blocks).as("distinct blocks").hasSize(10);
    }
}
