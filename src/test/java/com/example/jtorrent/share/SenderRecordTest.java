package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class SenderRecordTest {

    @Test
    void aRecordSurvivesEncodingAndDecoding() {
        SenderRecord record = new SenderRecord(List.of("https://relay.example.org", "tcp://203.0.113.5:7700"),
                List.of("203.0.113.9:6881", "[2001:db8::1]:6881"));

        SenderRecord again = SenderRecord.decode(record.encode());

        assertThat(again).isEqualTo(record);
    }

    @Test
    void aFullRecordStaysWithinTheLimitOfOneDhtItem() {
        List<String> relays = new ArrayList<>();
        for (int i = 0; i < SenderRecord.MAX_RELAYS; i++) {
            relays.add("https://" + "r".repeat(SenderRecord.MAX_RELAY_LENGTH - 20) + i + ".example");
        }
        List<String> addresses = new ArrayList<>();
        for (int i = 0; i < SenderRecord.MAX_ADDRESSES; i++) {
            addresses.add("[2001:db8:0:0:0:0:0:" + i + "]:65535");
        }

        byte[] encoded = new SenderRecord(relays, addresses).encode();

        assertThat(encoded.length).isLessThanOrEqualTo(1000);
        assertThat(SenderRecord.decode(encoded).relays()).hasSize(SenderRecord.MAX_RELAYS);
    }

    @Test
    void tooManyOrTooLongEntriesAreRefusedWhenEncoding() {
        assertThatThrownBy(() -> new SenderRecord(List.of("tcp://a:1", "tcp://b:1", "tcp://c:1", "tcp://d:1",
                "tcp://e:1"), List.of()).encode()).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SenderRecord(List.of("https://" + "x".repeat(200)), List.of()).encode())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SenderRecord(List.of(), List.of("1.2.3.4:1", "1.2.3.4:2", "1.2.3.4:3",
                "1.2.3.4:4", "1.2.3.4:5", "1.2.3.4:6", "1.2.3.4:7", "1.2.3.4:8", "1.2.3.4:9")).encode())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bytesThatAreNotARecordAreRefused() {
        for (String bad : new String[] {"", "garbage", "i42e", "le", "d1:vi2ee", "d1:vi1e1:rli5eee",
                "d1:vi1e1:r3:abce", "d1:vi1e1:rl3:abce1:a4:nopee"}) {
            assertThatThrownBy(() -> SenderRecord.decode(bad.getBytes(StandardCharsets.ISO_8859_1)))
                    .as("input %s", bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> SenderRecord.decode(new byte[1001])).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void entriesThatCannotBeUsedAreDroppedAndTheRestKept() {
        byte[] bytes = "d1:al9:not-an-ip16:203.0.113.9:6881e1:rl19:javascript:alert(1)25:https://relay.example.orge1:vi1ee"
                .getBytes(StandardCharsets.ISO_8859_1);

        SenderRecord record = SenderRecord.decode(bytes);

        assertThat(record.relays()).containsExactly("https://relay.example.org");
        assertThat(record.addresses()).containsExactly("203.0.113.9:6881");
    }

    @Test
    void moreEntriesThanTheLimitAreCutOffNotTrusted() {
        StringBuilder relays = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            String entry = "tcp://h" + i + ".io:7";
            relays.append(entry.length()).append(':').append(entry);
        }
        byte[] bytes = ("d1:ale1:rl" + relays + "e1:vi1ee").getBytes(StandardCharsets.ISO_8859_1);

        assertThat(SenderRecord.decode(bytes).relays()).hasSize(SenderRecord.MAX_RELAYS);
    }

    @Test
    void anUnknownKeyIsIgnoredSoLaterVersionsCanAddFields() {
        byte[] bytes = "d1:ale1:rl25:https://relay.example.orge1:vi1e1:zi5ee".getBytes(StandardCharsets.ISO_8859_1);

        assertThat(SenderRecord.decode(bytes).relays()).containsExactly("https://relay.example.org");
    }
}
