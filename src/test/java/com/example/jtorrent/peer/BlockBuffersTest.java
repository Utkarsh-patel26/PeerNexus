package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BlockBuffersTest {

    @Test
    void aReleasedBlockFrameIsGivenOutAgainOnceOnly() {
        byte[] frame = Message.newFrame(BlockBuffers.FRAME);
        frame[0] = Message.PIECE;
        Message message = Message.ofPooledFrame(frame);
        int before = BlockBuffers.free();

        message.release();
        message.release(); // a second release must not put the array in twice
        assertThat(BlockBuffers.free()).isEqualTo(before + 1);

        // drain the pool: the array comes out exactly once among the ones handed out
        java.util.List<byte[]> handedOut = new java.util.ArrayList<>();
        for (int i = 0; i < before + 2; i++) {
            handedOut.add(Message.newFrame(BlockBuffers.FRAME));
        }
        assertThat(handedOut.stream().filter(a -> a == frame).count()).isEqualTo(1);
        assertThat(handedOut.stream().distinct().count()).isEqualTo(handedOut.size());
        assertThat(BlockBuffers.free()).isZero();
    }

    @Test
    void framesOfOtherLengthsAreNotPooled() {
        byte[] small = Message.newFrame(100);
        small[0] = Message.HAVE;
        int before = BlockBuffers.free();
        Message.ofPooledFrame(small).release();
        assertThat(BlockBuffers.free()).isEqualTo(before);
        assertThat(Message.newFrame(100)).isNotSameAs(small).hasSize(100);
    }

    @Test
    void aMessageNotMadeFromAPooledFrameIgnoresRelease() {
        byte[] frame = new byte[BlockBuffers.FRAME];
        frame[0] = Message.PIECE;
        int before = BlockBuffers.free();
        Message.ofFrame(frame).release();
        assertThat(BlockBuffers.free()).isEqualTo(before);
    }

    @Test
    void thePoolHoldsOnlyAFewMegabytes() {
        for (int i = 0; i < 2_000; i++) {
            byte[] frame = new byte[BlockBuffers.FRAME];
            frame[0] = Message.PIECE;
            Message.ofPooledFrame(frame).release();
        }
        assertThat(BlockBuffers.free()).isLessThanOrEqualTo(512);
    }
}
