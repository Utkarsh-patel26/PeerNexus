package com.example.jtorrent.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoomLinkTest {

    private static byte[] bytes(int length, int seed) {
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) {
            out[i] = (byte) (seed + i * 7);
        }
        return out;
    }

    private static RoomLink sample() {
        return RoomLink.of(bytes(16, 1), bytes(32, 2), List.of(URI.create("https://relay.example.org"),
                URI.create("http://127.0.0.1:8443")), bytes(32, 3), "Friday movie night");
    }

    @Test
    void thePeerNexusFormRoundTripsEveryPart() {
        RoomLink link = RoomLink.parse(sample().peerNexus());

        assertThat(link.roomId()).isEqualTo(bytes(16, 1));
        assertThat(link.hostNodeId()).isEqualTo(bytes(32, 2));
        assertThat(link.key()).isEqualTo(bytes(32, 3));
        assertThat(link.relays()).containsExactly(URI.create("https://relay.example.org"),
                URI.create("http://127.0.0.1:8443"));
        assertThat(link.name()).isEqualTo("Friday movie night");
    }

    @Test
    void theHttpsFormRoundTripsAndKeepsTheKeyInTheFragment() {
        String text = sample().https();

        assertThat(text).startsWith("https://relay.example.org/r/");
        assertThat(text.substring(0, text.indexOf('#'))).as("what the relay sees").doesNotContain("k=");
        RoomLink link = RoomLink.parse(text);
        assertThat(link.key()).isEqualTo(bytes(32, 3));
        assertThat(link.hostNodeId()).isEqualTo(bytes(32, 2));
        assertThat(link.idText()).isEqualTo(sample().idText());
    }

    @Test
    void aTextIsRecognisedAsARoomLinkOnlyInTheTwoForms() {
        assertThat(RoomLink.isRoomLink(sample().peerNexus())).isTrue();
        assertThat(RoomLink.isRoomLink(sample().https())).isTrue();
        assertThat(RoomLink.isRoomLink("peernexus://s/ABC")).isFalse();
        assertThat(RoomLink.isRoomLink("https://example.org/s/ABC")).isFalse();
        assertThat(RoomLink.isRoomLink(null)).isFalse();
    }

    @Test
    void anUnknownParameterIsIgnoredAndADuplicateOrMissingOneIsRefused() {
        String link = sample().peerNexus();

        assertThat(RoomLink.parse(link + "&future=1").hostNodeId()).isEqualTo(bytes(32, 2));
        assertThatThrownBy(() -> RoomLink.parse(link.replaceAll("&k=[A-Z2-7a-z]+", "")))
                .isInstanceOf(RoomLinkException.class).hasMessageContaining("room key");
        assertThatThrownBy(() -> RoomLink.parse(link.replaceAll("n=[A-Z2-7a-z]+&", "")))
                .isInstanceOf(RoomLinkException.class).hasMessageContaining("host");
        assertThatThrownBy(() -> RoomLink.parse(link + "&dn=Again")).isInstanceOf(RoomLinkException.class)
                .hasMessageContaining("twice");
    }

    @Test
    void whitespaceAroundAPastedLinkIsIgnoredButNotInsideIt() throws Exception {
        String good = sample().peerNexus();

        assertThat(RoomLink.parse("  " + good + "\r\n").peerNexus()).isEqualTo(good);
        assertThatThrownBy(() -> RoomLink.parse(good.replace("&r=", "&r=\n"))).isInstanceOf(RoomLinkException.class);
    }

    @Test
    void malformedLinksAreRefusedWithAReasonAndNeverCrash() {
        String good = sample().peerNexus();
        List<String> bad = List.of("", "   ", "nonsense", "peernexus://room/", "peernexus://room/AAAA?n=x&k=y",
                good.replace("&r=", "&r=ftp%3A%2F%2Fx"), good.replace("&r=", "&r=https%3A%2F%2Fuser%3Apw%40host%2F&q="),
                good + " extra", good.replace("room/", "room/x/"),
                "https://relay.example.org/r/" + sample().idText(), "https://u@relay.example.org/r/x#n=a&k=b",
                "x".repeat(RoomLink.MAX_LINK_LENGTH + 1));

        for (String text : bad) {
            assertThatThrownBy(() -> RoomLink.parse(text)).as(text.length() > 80 ? "long" : "[" + text + "]")
                    .isInstanceOf(RoomLinkException.class);
        }
    }

    @Test
    void thePartsAreCheckedWhenALinkIsMadeToo() {
        List<URI> relay = List.of(URI.create("https://relay.example.org"));

        assertThatThrownBy(() -> RoomLink.of(bytes(15, 1), bytes(32, 2), relay, bytes(32, 3), null))
                .isInstanceOf(RoomLinkException.class);
        assertThatThrownBy(() -> RoomLink.of(bytes(16, 1), bytes(31, 2), relay, bytes(32, 3), null))
                .isInstanceOf(RoomLinkException.class);
        assertThatThrownBy(() -> RoomLink.of(bytes(16, 1), bytes(32, 2), relay, bytes(31, 3), null))
                .isInstanceOf(RoomLinkException.class);
        assertThatThrownBy(() -> RoomLink.of(bytes(16, 1), bytes(32, 2), List.of(), bytes(32, 3), null))
                .isInstanceOf(RoomLinkException.class).hasMessageContaining("relay");
        assertThatThrownBy(() -> RoomLink.of(bytes(16, 1), bytes(32, 2),
                List.of(URI.create("https://a.example"), URI.create("https://b.example"), URI.create("https://c.example"),
                        URI.create("https://d.example"), URI.create("https://e.example")), bytes(32, 3), null))
                .isInstanceOf(RoomLinkException.class).hasMessageContaining("Too many");
        assertThatThrownBy(() -> RoomLink.of(bytes(16, 1), bytes(32, 2), relay, bytes(32, 3), "a\u0007b"))
                .isInstanceOf(RoomLinkException.class);
        assertThatThrownBy(() -> RoomLink.of(bytes(16, 1), bytes(32, 2), relay, bytes(32, 3),
                "x".repeat(RoomLink.MAX_NAME_BYTES + 1))).isInstanceOf(RoomLinkException.class);
    }

    @Test
    void theAccessorsHandOutCopies() {
        RoomLink link = sample();
        byte[] key = link.key();
        Arrays.fill(key, (byte) 0);

        assertThat(link.key()).isEqualTo(bytes(32, 3));
    }
}
