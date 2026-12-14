package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

class RelayFrameTest {

    private static DataInputStream stream(byte[] bytes) {
        return new DataInputStream(new ByteArrayInputStream(bytes));
    }

    @Test
    void aFrameSurvivesTheRoundTripByteForByte() throws Exception {
        byte[] payload = new byte[1000];
        new java.util.Random(1).nextBytes(payload);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        new RelayFrame(RelayFrame.DATA, payload).writeTo(out);
        RelayFrame back = RelayFrame.readFrom(stream(out.toByteArray()));

        assertThat(back.type()).isEqualTo(RelayFrame.DATA);
        assertThat(back.payload()).isEqualTo(payload);
    }

    @Test
    void aSessionFrameCarriesItsIdAndTheRest() {
        RelayFrame frame = RelayFrame.forSession(RelayFrame.DATA, 0x0102030405060708L, new byte[] {9, 8});

        assertThat(frame.sessionId()).isEqualTo(0x0102030405060708L);
        assertThat(frame.afterSessionId()).containsExactly(9, 8);
    }

    @Test
    void aLengthAboveTheLimitIsRefusedBeforeAnythingIsAllocatedOrRead() {
        byte[] hostile = ByteBuffer.allocate(4).putInt(Integer.MAX_VALUE).array();

        assertThatThrownBy(() -> RelayFrame.readFrom(stream(hostile))).isInstanceOf(IOException.class)
                .hasMessageContaining("not allowed");
    }

    @Test
    void anEmptyOrNegativeLengthIsRefused() {
        assertThatThrownBy(() -> RelayFrame.readFrom(stream(new byte[] {0, 0, 0, 0}))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> RelayFrame.readFrom(stream(new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
                (byte) 0xFF}))).isInstanceOf(IOException.class);
    }

    @Test
    void aFrameCutShortIsAnErrorNotAHang() {
        byte[] cut = ByteBuffer.allocate(6).putInt(100).put((byte) 11).put((byte) 1).array();

        assertThatThrownBy(() -> RelayFrame.readFrom(stream(cut))).isInstanceOf(IOException.class);
    }

    @Test
    void aSessionFrameTooShortForItsIdIsRefused() {
        assertThatThrownBy(() -> new RelayFrame(RelayFrame.DATA, new byte[3]).sessionId())
                .isInstanceOf(IllegalArgumentException.class);
    }
}
