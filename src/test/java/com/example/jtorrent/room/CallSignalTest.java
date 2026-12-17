package com.example.jtorrent.room;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Call signalling over the room channel: long texts (a session description) in pieces that fit a room message. */
class CallSignalTest {

    private static String text(int length) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < length; i++) {
            text.append((char) ('a' + i % 26));
        }
        return text.toString();
    }

    @Test
    void aShortSignalIsOnePiece() {
        List<byte[]> pieces = CallSignal.pack("*", "{\"candidate\":1}", 1);

        assertThat(pieces).hasSize(1);
        CallSignal.Reassembler reassembler = new CallSignal.Reassembler();
        Optional<CallSignal.Signal> signal = reassembler.accept("sender", pieces.get(0));
        assertThat(signal).isPresent();
        assertThat(signal.get().to()).isEqualTo("*");
        assertThat(signal.get().data()).isEqualTo("{\"candidate\":1}");
    }

    @Test
    void aLongSignalIsSplitAndComesBackWhole() {
        String data = text(20_000);
        List<byte[]> pieces = CallSignal.pack("NODEID", data, 7);

        assertThat(pieces.size()).isGreaterThan(5);
        assertThat(pieces).allSatisfy(piece -> assertThat(piece.length).isLessThanOrEqualTo(Room.MAX_BODY_BYTES));
        CallSignal.Reassembler reassembler = new CallSignal.Reassembler();
        Optional<CallSignal.Signal> last = Optional.empty();
        for (int i = 0; i < pieces.size(); i++) {
            last = reassembler.accept("sender", pieces.get(i));
            if (i < pieces.size() - 1) {
                assertThat(last).as("nothing before the last piece").isEmpty();
            }
        }
        assertThat(last.get().data()).isEqualTo(data);
        assertThat(last.get().to()).isEqualTo("NODEID");
    }

    @Test
    void piecesMayArriveInAnyOrder() {
        String data = text(9_000);
        List<byte[]> pieces = new ArrayList<>(CallSignal.pack("*", data, 3));
        Collections.reverse(pieces);
        CallSignal.Reassembler reassembler = new CallSignal.Reassembler();
        Optional<CallSignal.Signal> last = Optional.empty();
        for (byte[] piece : pieces) {
            last = reassembler.accept("sender", piece);
        }

        assertThat(last.get().data()).isEqualTo(data);
    }

    @Test
    void twoSendersAtOnceDoNotMix() {
        CallSignal.Reassembler reassembler = new CallSignal.Reassembler();
        List<byte[]> a = CallSignal.pack("*", text(7_000), 1);
        List<byte[]> b = CallSignal.pack("*", text(7_000).toUpperCase(), 1);
        Optional<CallSignal.Signal> doneA = Optional.empty();
        Optional<CallSignal.Signal> doneB = Optional.empty();
        for (int i = 0; i < a.size(); i++) {
            Optional<CallSignal.Signal> x = reassembler.accept("A", a.get(i));
            Optional<CallSignal.Signal> y = reassembler.accept("B", b.get(i));
            if (x.isPresent()) {
                doneA = x;
            }
            if (y.isPresent()) {
                doneB = y;
            }
        }

        assertThat(doneA.get().data()).isEqualTo(text(7_000));
        assertThat(doneB.get().data()).isEqualTo(text(7_000).toUpperCase());
    }

    @Test
    void anAbsurdlyLongSignalIsRefusedAtTheSender() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> CallSignal.pack("*", text(CallSignal.MAX_CHARS + 1), 1))
                .isInstanceOf(RoomException.class).hasMessageContaining("too long");
    }

    @Test
    void garbageAndLiesAboutSizeAreIgnored() {
        CallSignal.Reassembler reassembler = new CallSignal.Reassembler();

        assertThat(reassembler.accept("x", "not json".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(reassembler.accept("x", "{\"t\":\"*\",\"i\":1,\"p\":0,\"n\":100000,\"d\":\"a\"}"
                .getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(reassembler.accept("x", "{\"t\":\"*\",\"i\":1,\"p\":5,\"n\":2,\"d\":\"a\"}"
                .getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(reassembler.accept("x", new byte[0])).isEmpty();
    }

    @Test
    void anIncompleteSignalIsForgottenWhenMoreThanAFewAreWaiting() {
        CallSignal.Reassembler reassembler = new CallSignal.Reassembler();
        for (int id = 0; id < 100; id++) {
            reassembler.accept("sender", CallSignal.pack("*", text(9_000), id).get(0));
        }

        assertThat(reassembler.waiting()).isLessThanOrEqualTo(CallSignal.MAX_WAITING);
    }

    @Test
    void whoItIsForIsPartOfWhatIsSent() {
        CallSignal.Reassembler reassembler = new CallSignal.Reassembler();
        CallSignal.Signal signal = reassembler.accept("s", CallSignal.pack("ABCD", "x", 1).get(0)).get();

        assertThat(signal.isFor("ABCD")).isTrue();
        assertThat(signal.isFor("EFGH")).isFalse();
        assertThat(reassembler.accept("s", CallSignal.pack("*", "x", 2).get(0)).get().isFor("EFGH")).isTrue();
    }
}
