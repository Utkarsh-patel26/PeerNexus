package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

/** A block that was read into a direct buffer is a PIECE message like any other, and its buffer is used again. */
class DirectMessageTest {

    private static ByteBuffer frame(int index, int begin, byte fill) {
        ByteBuffer buffer = Message.newDirectFrame();
        assertThat(buffer).as("direct buffers are on").isNotNull();
        buffer.clear();
        buffer.put((byte) Message.PIECE).putInt(index).putInt(begin);
        while (buffer.hasRemaining()) {
            buffer.put(fill);
        }
        buffer.flip();
        return buffer;
    }

    @Test
    void itReadsLikeAMessageFromAnArray() {
        ByteBuffer direct = frame(7, 32768, (byte) 5);
        Message message = Message.ofDirectFrame(direct);
        byte[] heapFrame = new byte[BlockBuffers.FRAME];
        direct.get(0, heapFrame);
        Message fromArray = Message.ofFrame(heapFrame);

        assertThat(message.isDirect()).isTrue();
        assertThat(message.type()).isEqualTo(Message.PIECE);
        assertThat(message.pieceIndex()).isEqualTo(7);
        assertThat(message.pieceBegin()).isEqualTo(32768);
        assertThat(message.pieceParams()).containsExactly(7, 32768);
        assertThat(message.payloadSize()).isEqualTo(BlockBuffers.FRAME - 1);
        assertThat(message.pieceBlock()).hasSize(16384).containsOnly((byte) 5);
        assertThat(message.payload()).isEqualTo(fromArray.payload());
        assertThat(message.serialize()).isEqualTo(fromArray.serialize());
        assertThat(message).isEqualTo(fromArray).hasSameHashCodeAs(fromArray);
        assertThat(message.toString()).contains("index=7").contains("begin=32768").contains("length=16384");
        assertThat(Message.ofFrame(heapFrame).isDirect()).isFalse();
        message.release();
    }

    @Test
    void theBlockIsABufferOfItsOwnOverTheSameBytes() {
        ByteBuffer direct = frame(1, 0, (byte) 9);
        Message message = Message.ofDirectFrame(direct);
        ByteBuffer block = message.pieceBlockBuffer();
        assertThat(block.isDirect()).isTrue();
        assertThat(block.remaining()).isEqualTo(16384);
        assertThat(block.get(0)).isEqualTo((byte) 9);
        // the position of the one does not move the other
        block.position(100);
        assertThat(message.pieceBlockBuffer().remaining()).isEqualTo(16384);
        assertThat(direct.position()).isZero();
        message.release();
    }

    @Test
    void releasingGivesTheBufferBackOnceOnly() {
        // take what is free so the count starts from zero
        while (Message.newDirectFrame() != null && BlockBuffers.freeDirect() > 0) {
            // drained
        }
        int before = BlockBuffers.freeDirect();
        ByteBuffer direct = frame(2, 0, (byte) 1);
        Message message = Message.ofDirectFrame(direct);
        message.release();
        message.release();
        assertThat(BlockBuffers.freeDirect()).isEqualTo(before + 1);
        assertThat(Message.newDirectFrame()).isSameAs(direct);
    }

    @Test
    void aMessageNotFromABlockFrameIsNotDirect() {
        assertThat(new Message(Message.HAVE, new byte[] {0, 0, 0, 1}).isDirect()).isFalse();
        assertThatThrownBy(() -> new Message(Message.HAVE, new byte[4]).pieceBlockBuffer()).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new Message(Message.HAVE, new byte[4]).pieceIndex()).isInstanceOf(IllegalStateException.class);
    }
}
