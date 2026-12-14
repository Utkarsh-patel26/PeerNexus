package com.example.jtorrent.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReleaseConfigTest {

    private static List<String> parse(String json) throws IOException {
        return ReleaseConfig.parse(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void theRelaysOfAReleaseAreReadInOrder() throws Exception {
        assertThat(parse("{\"relays\": [\"https://relay.example.org\", \"tcp://203.0.113.9:7700\"]}"))
                .containsExactly("https://relay.example.org", "tcp://203.0.113.9:7700");
    }

    @Test
    void anAddressThatCannotBeUsedIsLeftOutAndTheOthersStay() throws Exception {
        assertThat(parse("{\"relays\": [\"ftp://nope.example.org\", 5, \"https://relay.example.org\", \"\"]}"))
                .containsExactly("https://relay.example.org");
    }

    @Test
    void aDocumentWithoutRelaysOrOfTheWrongShapeGivesNone() throws Exception {
        assertThat(parse("{}")).isEmpty();
        assertThat(parse("{\"relays\": \"https://relay.example.org\"}")).isEmpty();
        assertThat(parse("[1, 2]")).isEmpty();
    }

    @Test
    void anOversizedDocumentIsRefusedBeforeItIsParsed() {
        String big = "{\"relays\": [" + "\"https://r.example.org\",".repeat(10_000) + "\"https://r.example.org\"]}";

        assertThatThrownBy(() -> parse(big)).isInstanceOf(IOException.class).hasMessageContaining("larger than");
    }

    @Test
    void aSourceBuildHasNoReleaseConfigurationAndSoNoRelayAtAll() {
        assertThat(ReleaseConfig.relays()).isEmpty();
        assertThat(new Config().getRelays()).isEmpty();
    }
}
