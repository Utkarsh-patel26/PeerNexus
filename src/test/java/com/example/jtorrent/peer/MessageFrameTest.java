package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MessageFrameTest {

    private static byte[] frameOf(int type, byte[] payload) {
        byte[] frame = new byte[1 + payload.length];
        frame[0] = (byte) type;
        System.arraycopy(payload, 0, frame, 1, payload.length);
        return frame;
    }

    @Test
    void aMessageInAFrameIsTheSameAsOneBuiltFromItsParts() {
        byte[] block = new byte[100];
        Arrays.fill(block, (byte) 7);
        byte[] payload = new byte[8 + block.length];
        payload[3] = 5; // piece 5
        payload[7] = 16; // offset 16
        System.arraycopy(block, 0, payload, 8, block.length);

        Message framed = Message.ofFrame(frameOf(Message.PIECE, payload));
        Message built = new Message(Message.PIECE, payload);

        assertThat(framed).isEqualTo(built).hasSameHashCodeAs(built);
        assertThat(framed.payload()).isEqualTo(payload);
        assertThat(framed.pieceParams()).containsExactly(5, 16);
        assertThat(framed.pieceBlock()).isEqualTo(block);
        assertThat(framed.serialize()).isEqualTo(built.serialize());
        assertThat(framed.toString()).isEqualTo(built.toString());
    }

    @Test
    void thePayloadIsNotCopiedAndPayloadGivesACopy() {
        byte[] frame = frameOf(Message.HAVE, new byte[] {0, 0, 0, 9});
        Message message = Message.ofFrame(frame);

        assertThat(message.payloadArray()).isSameAs(frame);
        assertThat(message.payloadOffset()).isEqualTo(1);
        byte[] copy = message.payload();
        copy[3] = 1;
        assertThat(message.havePieceIndex()).as("changing the copy leaves the message alone").isEqualTo(9);
    }

    @Test
    void aMessageWithNoPayloadIsJustTheTypeByte() {
        Message choke = Message.ofFrame(new byte[] {(byte) Message.CHOKE});

        assertThat(choke).isEqualTo(new Message(Message.CHOKE));
        assertThat(choke.payload()).isEmpty();
    }
}
