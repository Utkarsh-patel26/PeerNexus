package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.watchparty.PartyMessages.Source;
import com.example.jtorrent.watchparty.PartyMessages.State;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PartyMessagesTest {

    @Test
    void aStateRoundTrips() {
        Timeline line = new Timeline(12, true, 83_456, 1_700_000_000_123L, 1.25);

        State state = PartyMessages.readState(PartyMessages.state(line, BufferingPolicy.LAGGARD_CATCHES_UP));

        assertThat(state.timeline()).isEqualTo(line);
        assertThat(state.policy()).isEqualTo(BufferingPolicy.LAGGARD_CATCHES_UP);
    }

    @Test
    void aStateWithAnImpossibleValueIsRefused() {
        byte[] good = PartyMessages.state(new Timeline(1, true, 5, 6, 1.0), BufferingPolicy.PAUSE_ROOM);
        byte[] badPolicy = good.clone();
        badPolicy[good.length - 1] = 9;

        assertThat(PartyMessages.readState(badPolicy)).isNull();
        assertThat(PartyMessages.readState(PartyMessages.state(new Timeline(1, true, 5, 6, 40.0),
                BufferingPolicy.PAUSE_ROOM))).as("a speed of 40").isNull();
        assertThat(PartyMessages.readState(PartyMessages.state(new Timeline(1, true, 5, 6, Double.NaN),
                BufferingPolicy.PAUSE_ROOM))).isNull();
        assertThat(PartyMessages.readState(PartyMessages.state(new Timeline(1, true, -5, 6, 1.0),
                BufferingPolicy.PAUSE_ROOM))).isNull();
        assertThat(PartyMessages.readState(new byte[33])).isNull();
        assertThat(PartyMessages.readState(new byte[0])).isNull();
    }

    @Test
    void aSourceRoundTripsWithNonAsciiText() {
        Source source = new Source("magnet:?xt=urn:btih:abc&dn=Caf%C3%A9", 3, "Café — 日本語");

        assertThat(PartyMessages.readSource(PartyMessages.source(source))).isEqualTo(source);
    }

    @Test
    void aSourceThatIsCutShortOrTooBigIsRefused() {
        byte[] good = PartyMessages.source(new Source("magnet:?x", 0, "t"));

        for (int length = 0; length < good.length; length++) {
            assertThat(PartyMessages.readSource(java.util.Arrays.copyOf(good, length))).as("cut to " + length).isNull();
        }
        String huge = "x".repeat(PartyMessages.MAX_LOCATOR_BYTES + 1);
        assertThat(PartyMessages.readSource(PartyMessages.source(new Source(huge, 0, "")))).isNull();
        String longTitle = "y".repeat(PartyMessages.MAX_TITLE_BYTES + 1);
        assertThat(PartyMessages.readSource(PartyMessages.source(new Source("magnet:?x", 0, longTitle)))).isNull();
        assertThat(PartyMessages.readSource(PartyMessages.source(new Source("magnet:?x", -1, "")))).isNull();
    }

    @Test
    void pingsPongsAndBufferingReportsAreCheckedForTheirLength() {
        assertThat(PartyMessages.readPing(PartyMessages.ping(77))).isEqualTo(77L);
        assertThat(PartyMessages.readPing(new byte[7])).isNull();
        assertThat(PartyMessages.readPong(PartyMessages.pongBody(1, 2, 3))).containsExactly(1, 2, 3);
        assertThat(PartyMessages.readPong(new byte[23])).isNull();
        assertThat(PartyMessages.readBuffering(PartyMessages.buffering(true))).isTrue();
        assertThat(PartyMessages.readBuffering(PartyMessages.buffering(false))).isFalse();
        assertThat(PartyMessages.readBuffering(new byte[2])).isNull();
    }

    @Test
    void randomBytesNeverCrashAReader() {
        Random random = new Random(3);
        org.assertj.core.api.Assertions.assertThatCode(() -> {
            for (int i = 0; i < 2_000; i++) {
                byte[] noise = new byte[random.nextInt(80)];
                random.nextBytes(noise);
                PartyMessages.readState(noise);
                PartyMessages.readSource(noise);
                PartyMessages.readPong(noise);
                PartyMessages.readPing(noise);
                PartyMessages.readBuffering(noise);
            }
        }).doesNotThrowAnyException();
    }

    @Test
    void aControlCommandAndAGrantRoundTripAndWrongOnesAreRefused() {
        PartyMessages.Control seek = PartyMessages.readControl(PartyMessages.control(PartyMessages.ACTION_SEEK, 90_000));

        assertThat(seek).isEqualTo(new PartyMessages.Control(PartyMessages.ACTION_SEEK, 90_000));
        assertThat(PartyMessages.readControl(PartyMessages.control(9, 1))).as("unknown action").isNull();
        assertThat(PartyMessages.readControl(new byte[3])).as("too short").isNull();
        assertThat(PartyMessages.readGrant(PartyMessages.grant(true))).isTrue();
        assertThat(PartyMessages.readGrant(PartyMessages.grant(false))).isFalse();
        assertThat(PartyMessages.readGrant(new byte[2])).isNull();
    }
}
