package com.example.jtorrent.utp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class UtpPacketTest {

    private static final HexFormat HEX = HexFormat.of();

    @Test
    void theHeaderIsLaidOutAsBep29SaysByteForByte() {
        UtpPacket packet = new UtpPacket(UtpPacket.ST_DATA, 0x1234, 0x89abcdefL, 0x01020304L, 0x00100000L, 0xfffe,
                0x0102, null, "hi".getBytes(StandardCharsets.US_ASCII));

        // type 0 in the high nibble, version 1 in the low one; extension 0; connection_id; timestamp;
        // timestamp_difference; wnd_size; seq_nr; ack_nr; then the payload
        assertThat(HEX.formatHex(packet.encode())).isEqualTo(
                "01" + "00" + "1234" + "89abcdef" + "01020304" + "00100000" + "fffe" + "0102" + "6869");
    }

    @Test
    void everyTypeSitsInTheHighNibbleOfTheFirstByte() {
        int[] types = {UtpPacket.ST_DATA, UtpPacket.ST_FIN, UtpPacket.ST_STATE, UtpPacket.ST_RESET, UtpPacket.ST_SYN};
        String[] first = {"01", "11", "21", "31", "41"};
        for (int i = 0; i < types.length; i++) {
            byte[] encoded = new UtpPacket(types[i], 1, 0, 0, 0, 0, 0, null, null).encode();
            assertThat(HEX.formatHex(encoded, 0, 1)).as("type %d", types[i]).isEqualTo(first[i]);
            assertThat(encoded).hasSize(UtpPacket.HEADER_SIZE);
        }
    }

    @Test
    void theSelectiveAckExtensionFollowsTheHeaderAsBep29SaysAndItsBitsCountFromAckPlusTwo() {
        byte[] mask = {0b0000_0101, 0, 0, (byte) 0x80};
        UtpPacket packet = new UtpPacket(UtpPacket.ST_STATE, 7, 1, 2, 3, 100, 200, mask, null);

        // extension 1 in the header, then: next extension 0, length 4, the bitmask
        assertThat(HEX.formatHex(packet.encode())).isEqualTo(
                "21" + "01" + "0007" + "00000001" + "00000002" + "00000003" + "0064" + "00c8" + "00" + "04"
                        + "05000080");
        assertThat(packet.selectivelyAcked(202)).as("bit 0 is ack_nr + 2").isTrue();
        assertThat(packet.selectivelyAcked(203)).isFalse();
        assertThat(packet.selectivelyAcked(204)).as("bit 2").isTrue();
        assertThat(packet.selectivelyAcked(233)).as("bit 31, the high bit of the fourth byte").isTrue();
        assertThat(packet.selectivelyAcked(234)).as("past the mask").isFalse();
    }

    @Test
    void parsingRoundTripsAndSkipsUnknownExtensions() {
        UtpPacket packet = new UtpPacket(UtpPacket.ST_DATA, 65535, 0xffffffffL, 0, 1 << 20, 65535, 0,
                new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, new byte[] {9, 9, 9});
        assertThat(UtpPacket.parse(packet.encode(), packet.encode().length)).contains(packet);

        // an unknown extension (type 2, 3 bytes) before the payload is skipped
        byte[] withUnknown = HEX.parseHex("0102" + "0001" + "00000000" + "00000000" + "00000000" + "0001" + "0000"
                + "00" + "03" + "aabbcc" + "4142");
        UtpPacket parsed = UtpPacket.parse(withUnknown, withUnknown.length).orElseThrow();
        assertThat(parsed.payload()).isEqualTo("AB".getBytes(StandardCharsets.US_ASCII));
        assertThat(parsed.selectiveAck()).isNull();
    }

    @Test
    void malformedDatagramsAreRefused() {
        String header = "0001" + "00000000" + "00000000" + "00000000" + "0001" + "0000";
        String[] bad = {
            "02" + "00" + header,                       // version 2
            "51" + "00" + header,                       // type 5
            "01" + "00" + header.substring(0, 20),      // shorter than a header
            "01" + "01" + header + "00" + "08" + "0000", // extension longer than the datagram
            "21" + "01" + header + "00" + "03" + "000000", // selective ack of 3 bytes
            "01" + "02" + header + ("02" + "00").repeat(9) + "0000", // a chain of nine extensions
        };
        for (String hex : bad) {
            byte[] data = HEX.parseHex(hex);
            assertThat(UtpPacket.parse(data, data.length)).as(hex).isEmpty();
        }
        assertThatThrownBy(() -> new UtpPacket(5, 0, 0, 0, 0, 0, 0, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aBencodedDhtMessageIsNeverTakenForUtp() {
        byte[] ping = "d1:ad2:id20:abcdefghij0123456789e1:q4:ping1:t2:aa1:y1:qe".getBytes(StandardCharsets.US_ASCII);
        assertThat(UtpPacket.looksLikeUtp(ping, ping.length)).isFalse();
        byte[] syn = new UtpPacket(UtpPacket.ST_SYN, 1, 0, 0, 0, 1, 0, null, null).encode();
        assertThat(UtpPacket.looksLikeUtp(syn, syn.length)).isTrue();
    }
}
