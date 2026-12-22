package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.scheduler.PeerStats;
import com.example.jtorrent.storage.BlockRequest;
import com.example.jtorrent.storage.BlockRequestTracker;
import com.example.jtorrent.storage.PieceManager;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Endgame: once every remaining block is requested, outstanding blocks are requested from other peers too. */
@Timeout(20)
class EndgameSchedulerTest {

    private static final int BLOCK = PieceManager.BLOCK_SIZE;

    @Test
    void endgameSkipsOutstandingRequestsForDeselectedFiles() {
        int count = 65537;
        PieceManager manager = new PieceManager(count, BLOCK, (long) count * BLOCK);
        EndgameManager endgame = new EndgameManager(manager, tracker);
        InetSocketAddress first = new InetSocketAddress("127.0.0.1", 6881);
        InetSocketAddress second = new InetSocketAddress("127.0.0.1", 6882);
        tracker.addRequest(new BlockRequest(0, 0, BLOCK, first));
        int[] levels = new int[count];
        levels[count - 1] = 1;
        manager.setPieceLevels(levels);
        assertThat(endgame.update()).isFalse();
        tracker.addRequest(new BlockRequest(count - 1, 0, BLOCK, first));
        assertThat(endgame.update()).isTrue();
        BitSet available = new BitSet(count);
        available.set(0);
        assertThat(endgame.duplicateBlockFor(second, available)).isEmpty();
        available.set(count - 1);
        assertThat(endgame.duplicateBlockFor(second, available).orElseThrow().pieceIndex()).isEqualTo(count - 1);
        manager.setPieceLevels(new int[count]);
        assertThat(endgame.duplicateBlockFor(second, available)).isEmpty();
    }

    private final PieceManager pieces = new PieceManager(1, 4 * BLOCK, 4L * BLOCK);
    private final BlockRequestTracker tracker = new BlockRequestTracker(60_000L);
    private final AtomicInteger queue = new AtomicInteger(3);
    private final RequestScheduler scheduler = new RequestScheduler(tracker, pieces, new TransferStats(Logger.getLogger("endgame-stats"), "t"),
            Logger.getLogger("endgame-test"), queue::get);

    /** A connected peer that has the whole piece and records the REQUEST messages it is sent. */
    private final class Peer {
        final InetSocketAddress address;
        final ActivePeer active;
        final List<String> requests = new ArrayList<>();

        Peer(int n) throws IOException {
            address = new InetSocketAddress("127.0.0." + (n + 20), 6881);
            PeerConnection connection = mock(PeerConnection.class);
            BitSet all = new BitSet();
            all.set(0);
            when(connection.isConnected()).thenReturn(true);
            when(connection.getPeerBitfield()).thenReturn(all);
            when(connection.peerChoking()).thenReturn(false);
            org.mockito.Mockito.doAnswer(invocation -> {
                Message message = invocation.getArgument(0);
                if (message.type() == Message.REQUEST) {
                    ByteBuffer payload = ByteBuffer.wrap(message.payload());
                    payload.getInt();
                    requests.add(String.valueOf(payload.getInt() / BLOCK));
                }
                return null;
            }).when(connection).send(org.mockito.ArgumentMatchers.any(Message.class));
            active = new ActivePeer(address, connection, new PeerStats(address.toString(), address));
        }
    }

    @Test
    void cancelledRequestBeforeTheHintIsRetriedBeforeOpeningAnotherBlock() throws Exception {
        Peer a = new Peer(1);
        scheduler.useAffinity(true);
        scheduler.tick(List.of(a.active));
        assertThat(a.requests).containsExactly("0", "1", "2");
        assertThat(tracker.cancelRequest(tracker.findRequest(0, BLOCK, a.address))).isTrue();
        scheduler.tick(List.of(a.active));
        assertThat(a.requests).containsExactly("0", "1", "2", "1");
        assertThat(scheduler.endgame().isActive()).isFalse();
    }

    @Test
    void endgameBeginsExactlyWhenTheLastRemainingBlockIsRequestedAndNotBefore() throws Exception {
        Peer a = new Peer(1);
        Peer b = new Peer(2);

        scheduler.tick(List.of(a.active));
        assertThat(a.requests).containsExactly("0", "1", "2");
        assertThat(scheduler.endgame().isActive()).as("block 3 has not been requested yet").isFalse();

        queue.set(1);
        scheduler.tick(List.of(a.active, b.active));

        assertThat(b.requests).containsExactly("3");
        assertThat(scheduler.endgame().isActive()).as("the last block was just requested").isTrue();
    }

    @Test
    void inEndgameOutstandingBlocksAreRequestedFromOtherPeersNeverFromThePeerAlreadyAskedAndAtMostThreeTimes()
            throws Exception {
        Peer a = new Peer(1);
        Peer b = new Peer(2);
        Peer c = new Peer(3);
        Peer d = new Peer(4);
        scheduler.tick(List.of(a.active));
        queue.set(1);
        scheduler.tick(List.of(a.active, b.active));
        assertThat(scheduler.endgame().isActive()).isTrue();

        queue.set(2);
        scheduler.tick(List.of(a.active, b.active, c.active, d.active));
        assertThat(b.requests).as("b asked for block 3 first, then a duplicate of the oldest block")
                .containsExactly("3", "0");
        assertThat(a.requests).as("a is at its queue length").hasSize(3);
        assertThat(c.requests).containsExactly("0", "1");
        queue.set(5);
        scheduler.tick(List.of(a.active, b.active, c.active, d.active));

        assertThat(a.requests).as("a gets block 3 but never a block it already has").containsExactly("0", "1", "2", "3");
        for (int block = 0; block < 4; block++) {
            assertThat(tracker.requestersOf(0, block * BLOCK)).as("block %d", block).doesNotHaveDuplicates()
                    .hasSizeLessThanOrEqualTo(3);
        }
        assertThat(d.requests).as("d only got blocks that fewer than three peers had been asked for, the rest filled up")
                .containsExactly("1", "2");
    }

    @Test
    void whileAnyBlockIsStillUnrequestedNoDuplicateIsIssued() throws Exception {
        queue.set(2);
        Peer a = new Peer(1);
        Peer b = new Peer(2);

        scheduler.tick(List.of(a.active, b.active));

        assertThat(a.requests).containsExactly("0", "1");
        assertThat(b.requests).containsExactly("2", "3");
        assertThat(scheduler.endgame().isActive()).isTrue();
        assertThat(tracker.requestersOf(0, 0)).containsExactly(a.address);
    }

    @Test
    void whenABlockArrivesEveryRequestForItIsForgottenAndTheOtherPeersAreReturnedForCancel() throws Exception {
        Peer a = new Peer(1);
        Peer b = new Peer(2);
        scheduler.tick(List.of(a.active));
        queue.set(2);
        scheduler.tick(List.of(a.active, b.active));
        assertThat(tracker.requestersOf(0, 3 * BLOCK)).containsExactly(b.address);
        queue.set(5);
        scheduler.tick(List.of(a.active, b.active));
        assertThat(tracker.requestersOf(0, 0)).containsExactly(a.address, b.address);

        List<InetSocketAddress> losers = tracker.fulfillBlock(0, 0, b.address);

        assertThat(losers).containsExactly(a.address);
        assertThat(tracker.requestersOf(0, 0)).isEmpty();
        assertThat(tracker.isRequested(0, 0)).isFalse();
    }

    @Test
    void resetLeavesEndgame() throws Exception {
        Peer a = new Peer(1);
        queue.set(10);
        scheduler.tick(List.of(a.active));
        assertThat(scheduler.endgame().isActive()).isTrue();

        scheduler.endgame().reset();

        assertThat(scheduler.endgame().isActive()).isFalse();
    }
}
