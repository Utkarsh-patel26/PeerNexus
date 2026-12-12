package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MetadataServerTest {

    private static byte[] info(int length) {
        byte[] info = new byte[length];
        for (int i = 0; i < length; i++) {
            info[i] = (byte) (i * 31 + 7);
        }
        return info;
    }

    @Test
    void everyPieceIsServedAndTheLastOneIsShort() {
        byte[] info = info(MetadataMessage.PIECE_SIZE * 2 + 100);
        MetadataServer server = new MetadataServer(info);

        for (int piece = 0; piece < 3; piece++) {
            MetadataMessage answer = server.answer(MetadataMessage.createRequest(piece), piece);

            assertThat(answer.getMsgType()).isEqualTo(MetadataMessage.DATA);
            assertThat(answer.getPiece()).isEqualTo(piece);
            assertThat(answer.getTotalSize()).isEqualTo(info.length);
            int from = piece * MetadataMessage.PIECE_SIZE;
            assertThat(answer.getData()).isEqualTo(Arrays.copyOfRange(info, from,
                    Math.min(info.length, from + MetadataMessage.PIECE_SIZE)));
        }
    }

    @Test
    void aPieceThatDoesNotExistIsRejected() {
        MetadataServer server = new MetadataServer(info(100));

        assertThat(server.answer(MetadataMessage.createRequest(1), 0).getMsgType())
                .isEqualTo(MetadataMessage.REJECT);
        assertThat(server.answer(MetadataMessage.createRequest(-1), 0).getMsgType())
                .isEqualTo(MetadataMessage.REJECT);
        assertThat(server.answer(MetadataMessage.createRequest(Integer.MAX_VALUE), 0).getMsgType())
                .isEqualTo(MetadataMessage.REJECT);
    }

    @Test
    void aPeerThatKeepsAskingIsRejectedOnceItsBudgetIsUsed() {
        MetadataServer server = new MetadataServer(info(100));

        assertThat(server.answer(MetadataMessage.createRequest(0), MetadataServer.MAX_REQUESTS_PER_PEER - 1)
                .getMsgType()).isEqualTo(MetadataMessage.DATA);
        assertThat(server.answer(MetadataMessage.createRequest(0), MetadataServer.MAX_REQUESTS_PER_PEER)
                .getMsgType()).isEqualTo(MetadataMessage.REJECT);
    }

    @Test
    void aPeersOwnDataOrRejectNeedsNoAnswer() {
        MetadataServer server = new MetadataServer(info(100));

        assertThat(server.answer(MetadataMessage.createReject(0), 0)).isNull();
        assertThat(server.answer(MetadataMessage.createData(0, 100, new byte[100]), 0)).isNull();
    }
}
