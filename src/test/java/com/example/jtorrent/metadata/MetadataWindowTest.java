package com.example.jtorrent.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.peer.ExtendedMessage;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.MetadataMessage;
import com.example.jtorrent.peer.PeerConnection;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class MetadataWindowTest {
    @Test
    void outOfOrderDataAndDuplicatesDoNotOverfillTheWindow() throws Exception {
        var fetcher = new MetadataFetcher(new byte[20], new byte[20], new Config(), Logger.getLogger("metadata"));
        int block = MetadataMessage.PIECE_SIZE;
        byte[] info = new byte[block * (MetadataFetcher.REQUEST_WINDOW * 2) + 5];
        new java.util.Random(34).nextBytes(info);
        var replies = new ArrayDeque<Message>();
        var sent = new AtomicInteger();
        var connection = mock(PeerConnection.class);
        doAnswer(call -> {
            var request = MetadataMessage.fromExtendedMessage(ExtendedMessage.fromMessage(call.getArgument(0)));
            int index = request.getPiece();
            assertThat(index).isEqualTo(sent.getAndIncrement());
            int offset = index * block;
            var message = MetadataMessage.createData(index, info.length,
                    Arrays.copyOfRange(info, offset, Math.min(info.length, offset + block)))
                    .toExtendedMessage(1).toMessage();
            replies.addFirst(message);
            assertThat(replies.size()).isLessThanOrEqualTo(MetadataFetcher.REQUEST_WINDOW);
            return null;
        }).when(connection).send(any());
        when(connection.receive()).thenAnswer(new org.mockito.stubbing.Answer<Message>() {
            private Message duplicate;
            private int reads;

            @Override
            public Message answer(org.mockito.invocation.InvocationOnMock call) {
                reads++;
                if (reads == 1) {
                    assertThat(sent.get()).isEqualTo(MetadataFetcher.REQUEST_WINDOW);
                    duplicate = replies.removeFirst();
                    return duplicate;
                }
                return reads == 2 ? duplicate : replies.removeFirst();
            }
        });
        assertThat(fetcher.downloadMetadata(connection, 3, info.length)).isEqualTo(info);
        assertThat(sent.get()).isEqualTo(MetadataMessage.calculatePieceCount(info.length));
        assertThat(replies).isEmpty();
    }
}
