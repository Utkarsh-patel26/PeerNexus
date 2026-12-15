package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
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
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A seeder 100 ms away on a 10 MB/s link, in virtual time (no waiting): a queue sized by what the link can carry
 * keeps it busy, a fixed short queue leaves it idle for most of every round trip.
 */
class RequestSchedulerLatencyTest {

    private static final int PIECE = 262_144;
    private static final int PIECES = 800; // 200 MiB: more than the link carries in the run
    private static final double LINK_BYTES_PER_MS = 10_000.0; // 10 MB/s
    private static final double ONE_WAY_MS = 50.0; // round trip 100 ms
    private static final int RUN_MS = 14_000;
    private static final int MEASURE_FROM_MS = 8_000; // after slow start

    private record InFlight(double arrivesAt, int piece, int offset, int length) {
    }

    /** Fraction of the link rate that was carried between {@code MEASURE_FROM_MS} and the end. */
    private static double carried(boolean adaptive) throws Exception {
        long[] now = {0};
        PieceManager pieces = new PieceManager(PIECES, PIECE, (long) PIECES * PIECE);
        BlockRequestTracker tracker = new BlockRequestTracker();
        tracker.setLimits(4000, 100_000);
        tracker.setClock(() -> now[0]);
        PeerConnection connection = mock(PeerConnection.class);
        InetSocketAddress address = new InetSocketAddress("127.0.0.1", 6881);
        BitSet all = new BitSet(PIECES);
        all.set(0, PIECES);
        when(connection.isConnected()).thenReturn(true);
        when(connection.peerChoking()).thenReturn(false);
        when(connection.getPeerBitfield()).thenReturn(all);

        List<InFlight> inFlight = new ArrayList<>();
        double[] serverFreeAt = {0};
        doAnswer(invocation -> {
            Message message = invocation.getArgument(0);
            if (message.type() == Message.REQUEST) {
                ByteBuffer b = ByteBuffer.wrap(message.payload());
                int piece = b.getInt();
                int offset = b.getInt();
                int length = b.getInt();
                double reaches = now[0] + ONE_WAY_MS;
                double start = Math.max(reaches, serverFreeAt[0]);
                serverFreeAt[0] = start + length / LINK_BYTES_PER_MS;
                inFlight.add(new InFlight(serverFreeAt[0] + ONE_WAY_MS, piece, offset, length));
            }
            return null;
        }).when(connection).send(any(Message.class));

        Logger logger = Logger.getLogger("latency");
        RequestScheduler scheduler;
        if (adaptive) {
            PeerWindows windows = new PeerWindows(() -> 15, () -> now[0] * 1_000_000L, () -> 15_000L);
            tracker.setPeerTimeout(windows::timeoutMillisFor);
            scheduler = new RequestScheduler(tracker, pieces, new TransferStats(logger, "Download"), logger, () -> 15,
                    windows, () -> now[0]);
        } else {
            scheduler = new RequestScheduler(tracker, pieces, new TransferStats(logger, "Download"), logger, () -> 5);
        }
        ActivePeer peer = new ActivePeer(address, connection, new PeerStats("p", address));

        long measured = 0;
        for (long t = 0; t <= RUN_MS; t++) {
            now[0] = t;
            for (int i = 0; i < inFlight.size();) {
                InFlight arrived = inFlight.get(i);
                if (arrived.arrivesAt() <= t) {
                    inFlight.remove(i);
                    scheduler.blockReceived(address, arrived.piece(), arrived.offset(), arrived.length());
                    tracker.fulfillBlock(arrived.piece(), arrived.offset(), address);
                    pieces.markBlockReceived(arrived.piece(), arrived.offset());
                    if (t >= MEASURE_FROM_MS) {
                        measured += arrived.length();
                    }
                    scheduler.refill(peer);
                } else {
                    i++;
                }
            }
            if (t % 250 == 0) {
                scheduler.tick(List.of(peer));
            }
        }
        return measured / ((RUN_MS - MEASURE_FROM_MS) * LINK_BYTES_PER_MS);
    }

    @Test
    void aQueueSizedByTheLinkKeepsAFarAwaySeederBusy() throws Exception {
        assertThat(carried(true)).as("share of the 10 MB/s link carried").isGreaterThanOrEqualTo(0.90);
    }

    @Test
    void aFixedQueueOfFiveLeavesTheLinkMostlyIdle() throws Exception {
        assertThat(carried(false)).as("share of the 10 MB/s link carried").isLessThan(0.15);
    }
}
