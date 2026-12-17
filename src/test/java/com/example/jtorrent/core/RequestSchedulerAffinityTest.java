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
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Whole-piece affinity: a piece comes from one peer where it can. Measured as how many different peers the blocks of a
 * piece came from, in a swarm of ten equally fast peers asked for eight blocks at a time, pieces of 64 blocks (1 MiB).
 */
@Timeout(60)
class RequestSchedulerAffinityTest {

    private static final int PIECES = 100;
    private static final int BLOCKS_PER_PIECE = 64;
    private static final int BLOCK = 16384;
    private static final int PEERS = 10;

    private record Swarm(Map<Integer, Set<InetSocketAddress>> sources, int rounds, int maxPartialPieces) {
    }

    private Swarm download(boolean affinity) throws Exception {
        PieceManager pieceManager = new PieceManager(PIECES, BLOCKS_PER_PIECE * BLOCK, (long) PIECES * BLOCKS_PER_PIECE * BLOCK);
        BlockRequestTracker tracker = new BlockRequestTracker();
        tracker.setLimits(1000, 1000);
        Logger logger = Logger.getLogger("affinity");
        RequestScheduler scheduler = new RequestScheduler(tracker, pieceManager, new TransferStats(logger, "Download"),
                logger, () -> 8);
        scheduler.useAffinity(affinity);
        BitSet all = new BitSet(PIECES);
        all.set(0, PIECES);
        List<ActivePeer> peers = new ArrayList<>();
        List<List<Message>> sent = new ArrayList<>();
        for (int i = 0; i < PEERS; i++) {
            PeerConnection connection = mock(PeerConnection.class);
            when(connection.isConnected()).thenReturn(true);
            when(connection.peerChoking()).thenReturn(false);
            when(connection.getPeerBitfield()).thenReturn(all);
            List<Message> requests = new ArrayList<>();
            org.mockito.Mockito.doAnswer(invocation -> {
                requests.add(invocation.getArgument(0));
                return null;
            }).when(connection).send(org.mockito.ArgumentMatchers.any(Message.class));
            InetSocketAddress address = new InetSocketAddress("127.0.0." + (i + 1), 6881);
            peers.add(new ActivePeer(address, connection, new PeerStats("p" + i, address)));
            sent.add(requests);
        }
        Map<Integer, Set<InetSocketAddress>> sources = new HashMap<>();
        int rounds = 0;
        int maxPartial = 0;
        Map<Integer, Integer> received = new HashMap<>();
        int[] done = new int[1];
        while (done[0] < PIECES * BLOCKS_PER_PIECE && rounds < 5000) {
            rounds++;
            scheduler.tick(peers);
            for (int i = 0; i < PEERS; i++) {
                List<Message> requests = sent.get(i);
                // each peer answers one request per round: equally fast peers
                if (!requests.isEmpty()) {
                    Message request = requests.remove(0);
                    if (request.type() != Message.REQUEST) {
                        continue;
                    }
                    ByteBuffer b = ByteBuffer.wrap(request.payload());
                    int piece = b.getInt();
                    int offset = b.getInt();
                    InetSocketAddress from = peers.get(i).getAddress();
                    sources.computeIfAbsent(piece, k -> new HashSet<>()).add(from);
                    tracker.fulfillBlock(piece, offset, from);
                    pieceManager.markBlockReceived(piece, offset);
                    int count = received.merge(piece, 1, Integer::sum);
                    done[0]++;
                    if (count == BLOCKS_PER_PIECE) {
                        pieceManager.setPieceState(piece, com.example.jtorrent.storage.PieceState.COMPLETE);
                    }
                }
            }
            maxPartial = Math.max(maxPartial, (int) received.values().stream().filter(c -> c < BLOCKS_PER_PIECE).count());
        }
        assertThat(done[0]).as("blocks received").isEqualTo(PIECES * BLOCKS_PER_PIECE);
        return new Swarm(sources, rounds, maxPartial);
    }

    private static double averageSources(Swarm swarm) {
        return swarm.sources().values().stream().mapToInt(Set::size).average().orElse(0);
    }

    /** The one peer that owns the last piece goes silent: the others must finish it, not wait for it. */
    @Test
    void whenThePeerThatOwnsTheLastPieceGoesSilentTheOthersFinishIt() throws Exception {
        PieceManager pieceManager = new PieceManager(1, 4 * BLOCK, 4L * BLOCK);
        BlockRequestTracker tracker = new BlockRequestTracker();
        tracker.setLimits(1000, 1000);
        Logger logger = Logger.getLogger("affinity-last");
        RequestScheduler scheduler = new RequestScheduler(tracker, pieceManager, new TransferStats(logger, "Download"),
                logger, () -> 2);
        BitSet all = new BitSet(1);
        all.set(0);
        List<List<Message>> sent = new ArrayList<>();
        List<ActivePeer> peers = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            PeerConnection connection = mock(PeerConnection.class);
            when(connection.isConnected()).thenReturn(true);
            when(connection.peerChoking()).thenReturn(false);
            when(connection.getPeerBitfield()).thenReturn(all);
            List<Message> requests = new ArrayList<>();
            org.mockito.Mockito.doAnswer(invocation -> {
                requests.add(invocation.getArgument(0));
                return null;
            }).when(connection).send(org.mockito.ArgumentMatchers.any(Message.class));
            InetSocketAddress address = new InetSocketAddress("127.0.0." + (i + 1), 6881);
            peers.add(new ActivePeer(address, connection, new PeerStats("p" + i, address)));
            sent.add(requests);
        }
        scheduler.tick(peers.subList(0, 1)); // the first peer takes the piece (two requests: its queue)
        assertThat(sent.get(0)).hasSize(2);
        // the first peer is silent: its requests are dropped, as a timeout or a choke does
        tracker.cancelPeerRequests(peers.get(0).getAddress());
        scheduler.peerGone(peers.get(0).getAddress());
        scheduler.tick(peers.subList(1, 2));
        scheduler.tick(peers.subList(1, 2));
        assertThat(sent.get(1)).as("the second peer asked for blocks of the piece").isNotEmpty();
    }

    @Test
    void whenTheOwnerIsStillThereButHasAskedForAllItsBlocksAnotherPeerHelpsWithTheRest() throws Exception {
        PieceManager pieceManager = new PieceManager(1, 8 * BLOCK, 8L * BLOCK);
        BlockRequestTracker tracker = new BlockRequestTracker();
        tracker.setLimits(1000, 1000);
        Logger logger = Logger.getLogger("affinity-help");
        RequestScheduler scheduler = new RequestScheduler(tracker, pieceManager, new TransferStats(logger, "Download"),
                logger, () -> 3);
        BitSet all = new BitSet(1);
        all.set(0);
        List<List<Message>> sent = new ArrayList<>();
        List<ActivePeer> peers = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            PeerConnection connection = mock(PeerConnection.class);
            when(connection.isConnected()).thenReturn(true);
            when(connection.peerChoking()).thenReturn(false);
            when(connection.getPeerBitfield()).thenReturn(all);
            List<Message> requests = new ArrayList<>();
            org.mockito.Mockito.doAnswer(invocation -> {
                requests.add(invocation.getArgument(0));
                return null;
            }).when(connection).send(org.mockito.ArgumentMatchers.any(Message.class));
            InetSocketAddress address = new InetSocketAddress("127.0.0." + (i + 1), 6881);
            peers.add(new ActivePeer(address, connection, new PeerStats("p" + i, address)));
            sent.add(requests);
        }
        scheduler.tick(peers.subList(0, 1));
        scheduler.tick(peers.subList(1, 2));
        assertThat(sent.get(0)).hasSize(3);
        assertThat(sent.get(1)).as("with no other piece to start, the second peer takes blocks of the first one's piece")
                .hasSize(3);
    }

    @Test
    void withAffinityAPieceComesFromFewerPeersAndNothingIsSlower() throws IOException, Exception {
        Swarm without = download(false);
        Swarm with = download(true);
        System.out.printf("pieces of %d blocks, %d peers: without affinity %.2f peers per piece, %d rounds, up to %d partial pieces;"
                + " with affinity %.2f peers per piece, %d rounds, up to %d partial pieces%n", BLOCKS_PER_PIECE, PEERS,
                averageSources(without), without.rounds(), without.maxPartialPieces(), averageSources(with), with.rounds(),
                with.maxPartialPieces());
        assertThat(averageSources(with)).isLessThan(averageSources(without) / 2);
        assertThat(with.rounds()).as("rounds to get everything").isLessThanOrEqualTo(without.rounds() + 5);
    }
}
