package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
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
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** A piece that has been started is finished before another is started (strict priority). */
class RequestSchedulerStrictPriorityTest {

    private static final int PIECES = 200;
    private static final int PIECE = 65536;

    @Test
    void aPipelineOfRequestsIsSpentOnFewPiecesSoPiecesCompleteInsteadOfAllStartingAtOnce() throws Exception {
        PieceManager pieceManager = new PieceManager(PIECES, PIECE, (long) PIECES * PIECE);
        PeerConnection connection = mock(PeerConnection.class);
        InetSocketAddress address = new InetSocketAddress("127.0.0.1", 6881);
        BitSet all = new BitSet(PIECES);
        all.set(0, PIECES);
        when(connection.isConnected()).thenReturn(true);
        when(connection.peerChoking()).thenReturn(false);
        when(connection.getPeerBitfield()).thenReturn(all);
        Logger logger = Logger.getLogger("strict");
        RequestScheduler scheduler = new RequestScheduler(new BlockRequestTracker(), pieceManager,
                new TransferStats(logger, "Download"), logger);

        scheduler.tick(List.of(new ActivePeer(address, connection, new PeerStats("p", address))));

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(connection, org.mockito.Mockito.atLeastOnce()).send(sent.capture());
        int requests = 0;
        Set<Integer> pieces = new HashSet<>();
        for (Message message : sent.getAllValues()) {
            if (message.type() == Message.REQUEST) {
                requests++;
                pieces.add(ByteBuffer.wrap(message.payload()).getInt());
            }
        }
        assertThat(requests).as("a full pipeline").isGreaterThanOrEqualTo(15);
        assertThat(pieces.size()).as("pieces touched by %d requests of 4 blocks each", requests)
                .isLessThanOrEqualTo(requests / 4 + 1);
    }
}
