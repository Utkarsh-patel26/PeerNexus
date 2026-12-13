package com.example.jtorrent.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LsdMessageTest {

    private static final byte[] HASH = HexFormat.of().parseHex("0123456789abcdef0123456789abcdef01234567");

    private static Optional<LsdMessage> parse(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
        return LsdMessage.parse(bytes, bytes.length);
    }

    @Test
    void theAnnouncementHasTheExactLayoutOfBep14() {
        byte[] bytes = new LsdMessage(6881, List.of(HASH), "c00k1e").encode(LsdMessage.IPV4_HOST);

        assertThat(new String(bytes, StandardCharsets.ISO_8859_1)).isEqualTo("BT-SEARCH * HTTP/1.1\r\n"
                + "Host: 239.192.152.143:6771\r\n"
                + "Port: 6881\r\n"
                + "Infohash: 0123456789abcdef0123456789abcdef01234567\r\n"
                + "cookie: c00k1e\r\n"
                + "\r\n\r\n");
    }

    @Test
    void anAnnouncementReadsBackWithEveryInfoHash() {
        byte[] other = new byte[20];
        other[0] = 7;
        byte[] bytes = new LsdMessage(51413, List.of(HASH, other), "abc").encode(LsdMessage.IPV6_HOST);

        LsdMessage read = LsdMessage.parse(bytes, bytes.length).orElseThrow();

        assertThat(read.port()).isEqualTo(51413);
        assertThat(read.cookie()).isEqualTo("abc");
        assertThat(read.infoHashes()).containsExactly(HASH, other);
        assertThat(new String(bytes, StandardCharsets.ISO_8859_1)).contains("Host: [ff15::efc0:988f]:6771\r\n");
    }

    @Test
    void headersAreReadWithoutRegardToCaseAndTheCookieIsOptional() {
        LsdMessage read = parse("BT-SEARCH * HTTP/1.1\r\nhost: 239.192.152.143:6771\r\nPORT: 7000\r\n"
                + "infohash: 0123456789ABCDEF0123456789ABCDEF01234567\r\n\r\n\r\n").orElseThrow();

        assertThat(read.port()).isEqualTo(7000);
        assertThat(read.infoHashes()).containsExactly(HASH);
        assertThat(read.cookie()).isEmpty();
    }

    @Test
    void anythingThatIsNotAWellFormedAnnouncementIsIgnored() {
        String good = "Port: 6881\r\nInfohash: 0123456789abcdef0123456789abcdef01234567\r\n\r\n";
        for (String bad : new String[] {
                "",
                "garbage",
                "M-SEARCH * HTTP/1.1\r\n" + good,
                "BT-SEARCH * HTTP/1.1\r\nInfohash: 0123456789abcdef0123456789abcdef01234567\r\n\r\n",
                "BT-SEARCH * HTTP/1.1\r\nPort: 0\r\nInfohash: 0123456789abcdef0123456789abcdef01234567\r\n\r\n",
                "BT-SEARCH * HTTP/1.1\r\nPort: 70000\r\nInfohash: 0123456789abcdef0123456789abcdef01234567\r\n\r\n",
                "BT-SEARCH * HTTP/1.1\r\nPort: x\r\nInfohash: 0123456789abcdef0123456789abcdef01234567\r\n\r\n",
                "BT-SEARCH * HTTP/1.1\r\nPort: 6881\r\n\r\n",
                "BT-SEARCH * HTTP/1.1\r\nPort: 6881\r\nInfohash: 0123\r\n\r\n",
                "BT-SEARCH * HTTP/1.1\r\nPort: 6881\r\nInfohash: zz23456789abcdef0123456789abcdef01234567\r\n\r\n"}) {
            assertThat(parse(bad)).as(bad).isEmpty();
        }
    }

    @Test
    void anOversizedDatagramIsIgnoredAndTheNumberOfHashesIsCapped() {
        StringBuilder many = new StringBuilder("BT-SEARCH * HTTP/1.1\r\nPort: 6881\r\n");
        for (int i = 0; i < 20; i++) {
            many.append(String.format("Infohash: %040x\r\n", i + 1));
        }
        many.append("\r\n");
        assertThat(parse(many.toString())).hasValueSatisfying(m ->
                assertThat(m.infoHashes()).hasSize(LsdMessage.MAX_HASHES));

        String huge = "BT-SEARCH * HTTP/1.1\r\nPort: 6881\r\nInfohash: 0123456789abcdef0123456789abcdef01234567\r\n"
                + "X: " + "a".repeat(LsdMessage.MAX_SIZE) + "\r\n\r\n";
        assertThat(parse(huge)).isEmpty();
    }

    @Test
    void encodingRefusesMoreHashesThanFitInOneAnnouncement() {
        List<byte[]> hashes = new ArrayList<>();
        for (int i = 0; i <= LsdMessage.MAX_HASHES; i++) {
            hashes.add(new byte[20]);
        }
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new LsdMessage(1, hashes, "c")
                .encode(LsdMessage.IPV4_HOST)).isInstanceOf(IllegalArgumentException.class);
    }
}
