package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The scheduler thread and a peer's receive thread issue requests at once: no block is asked for twice. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RequestSchedulerConcurrencyTest {

    private static final int BLOCK = PieceManager.BLOCK_SIZE;

    @Test
    void schedulingReusesTheSnapshotUntilThePeersInventoryChanges() {
        PeerConnection connection = new PeerConnection(new byte[20], new byte[20]);
        connection.setPeerBitfield(BitSet.valueOf(new long[] {1}), 2);
        ActivePeer peer = new ActivePeer(new InetSocketAddress("127.0.0.9", 6881), connection, null);
        BitSet first = peer.schedulingBitfield();
        assertThat(peer.schedulingBitfield()).isSameAs(first);
        connection.updatePeerHasPiece(0, 2);
        connection.updatePeerHasPiece(2, 2);
        assertThat(peer.schedulingBitfield()).isSameAs(first);
        assertThat(connection.isPeerSeeder()).isFalse();
        connection.updatePeerHasPiece(1, 2);
        assertThat(peer.schedulingBitfield().cardinality()).isEqualTo(2);
        assertThat(first.cardinality()).isEqualTo(1);
        assertThat(connection.isPeerSeeder()).isTrue();
        peer.getBitfield().clear();
        assertThat(peer.schedulingBitfield().cardinality()).isEqualTo(2);
    }

    @Test
    void aBlockBeingSentByOneThreadIsNotPickedByAnother() throws Exception {
        PieceManager pieces = new PieceManager(1, 4 * BLOCK, 4L * BLOCK);
        RequestScheduler scheduler = new RequestScheduler(new BlockRequestTracker(60_000L), pieces,
                new TransferStats(Logger.getLogger("race-stats"), "t"), Logger.getLogger("race"), () -> 4);
        InetSocketAddress address = new InetSocketAddress("127.0.0.9", 6881);
        PeerConnection connection = mock(PeerConnection.class);
        BitSet all = new BitSet();
        all.set(0);
        when(connection.isConnected()).thenReturn(true);
        when(connection.getPeerBitfield()).thenReturn(all);
        when(connection.peerChoking()).thenReturn(false);
        List<Integer> requested = new CopyOnWriteArrayList<>();
        CountDownLatch firstSendEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        org.mockito.Mockito.doAnswer(invocation -> {
            Message message = invocation.getArgument(0);
            if (message.type() == Message.REQUEST) {
                ByteBuffer payload = ByteBuffer.wrap(message.payload());
                payload.getInt();
                requested.add(payload.getInt() / BLOCK);
                if (first.getAndSet(false)) {
                    firstSendEntered.countDown();
                    release.await(5, TimeUnit.SECONDS); // a slow send on the scheduler thread
                }
            }
            return null;
        }).when(connection).send(org.mockito.ArgumentMatchers.any(Message.class));
        ActivePeer peer = new ActivePeer(address, connection, new PeerStats(address.toString(), address));

        Thread schedulerThread = new Thread(() -> scheduler.tick(List.of(peer)));
        schedulerThread.start();
        assertThat(firstSendEntered.await(10, TimeUnit.SECONDS)).isTrue();
        scheduler.issueMoreRequests(List.of(peer)); // the receive thread, while that send is in progress
        release.countDown();
        schedulerThread.join(10_000);

        assertThat(requested).as("blocks requested").doesNotHaveDuplicates().containsExactlyInAnyOrder(0, 1, 2, 3);
    }
}
