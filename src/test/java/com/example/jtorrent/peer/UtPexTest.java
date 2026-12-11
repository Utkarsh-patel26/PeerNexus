package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.parser.BencodeParser;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class UtPexTest {

    private static InetSocketAddress v4(String ip, int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(ip), port);
    }

    @Test
    void encodesAddedPeersAsSixByteCompactEntriesWithTheirFlags() throws Exception {
        byte[] payload = UtPex.encode(List.of(v4("1.2.3.4", 6881), v4("10.0.0.9", 51413)), List.of(0x02, 0x10),
                List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> dictionary = (Map<String, Object>) new BencodeParser(payload).parse();
        assertThat((byte[]) dictionary.get("added")).containsExactly(1, 2, 3, 4, 0x1A, (byte) 0xE1,
                10, 0, 0, 9, (byte) 0xC8, (byte) 0xD5);
        assertThat((byte[]) dictionary.get("added.f")).containsExactly(0x02, 0x10);
        assertThat((byte[]) dictionary.get("dropped")).isEmpty();
        assertThat(dictionary).doesNotContainKeys("added6", "added6.f", "dropped6");
    }

    @Test
    void encodesDroppedPeersAndIPv6PeersInTheirOwnKeys() throws Exception {
        InetSocketAddress six = new InetSocketAddress(InetAddress.getByName("2001:db8::1"), 6881);
        InetSocketAddress gone = v4("192.168.1.5", 80);

        byte[] payload = UtPex.encode(List.of(six), List.of(0x01), List.of(gone));

        @SuppressWarnings("unchecked")
        Map<String, Object> dictionary = (Map<String, Object>) new BencodeParser(payload).parse();
        assertThat((byte[]) dictionary.get("dropped")).containsExactly(192, (byte) 168, 1, 5, 0, 80);
        assertThat((byte[]) dictionary.get("added6")).hasSize(18).startsWith(0x20, 0x01, 0x0d, (byte) 0xb8);
        assertThat((byte[]) dictionary.get("added6.f")).containsExactly(0x01);
        assertThat((byte[]) dictionary.get("added")).isEmpty();
    }

    @Test
    void whatIsEncodedDecodesToTheSamePeers() throws Exception {
        InetSocketAddress six = new InetSocketAddress(InetAddress.getByName("2001:db8::1"), 6881);
        List<InetSocketAddress> added = List.of(v4("1.2.3.4", 6881), six, v4("10.0.0.9", 51413));

        UtPex.Message decoded = UtPex.decode(UtPex.encode(added, List.of(2, 1, 0), List.of(v4("9.9.9.9", 9))));

        assertThat(decoded.added()).containsExactlyInAnyOrderElementsOf(added);
        assertThat(decoded.addedFlags()).hasSize(3);
        assertThat(decoded.addedFlags().get(decoded.added().indexOf(six))).isEqualTo(1);
        assertThat(decoded.addedFlags().get(decoded.added().indexOf(v4("1.2.3.4", 6881)))).isEqualTo(2);
        assertThat(decoded.dropped()).containsExactly(v4("9.9.9.9", 9));
    }

    @Test
    void aMessageFromAnotherClientWithMissingKeysAndShortFlagsDecodes() throws Exception {
        // d5:added6:<1.2.3.4:6881>e   (no added.f, no dropped)
        byte[] payload = BencodeParser.encode(Map.of("added", new byte[] {1, 2, 3, 4, 0x1A, (byte) 0xE1}));

        UtPex.Message decoded = UtPex.decode(payload);

        assertThat(decoded.added()).containsExactly(v4("1.2.3.4", 6881));
        assertThat(decoded.addedFlags()).containsExactly(0);
        assertThat(decoded.dropped()).isEmpty();
    }

    @Test
    void entriesWithAnImpossiblePortAreSkippedButTheRestIsKept() throws Exception {
        byte[] payload = BencodeParser.encode(Map.of("added", new byte[] {1, 1, 1, 1, 0, 0, 2, 2, 2, 2, 0, 80}));

        assertThat(UtPex.decode(payload).added()).containsExactly(v4("2.2.2.2", 80));
    }

    @Test
    void aCompactListThatIsNotAMultipleOfTheEntrySizeIsRefused() throws Exception {
        byte[] payload = BencodeParser.encode(Map.of("added", new byte[7]));

        assertThatThrownBy(() -> UtPex.decode(payload)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("added has 7 bytes, which is not a whole number of 6-byte entries");
    }

    @Test
    void anythingButADictionaryIsRefused() throws Exception {
        assertThatThrownBy(() -> UtPex.decode("3:abc".getBytes()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("A ut_pex message must be a dictionary");
    }
}
