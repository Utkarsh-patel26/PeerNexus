package com.example.jtorrent.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.BencodeParser;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HttpTrackerMinIntervalTest {

    private AnnounceResponse parse(Map<String, Object> dict) throws Exception {
        try (HttpTrackerClient client = new HttpTrackerClient(URI.create("http://127.0.0.1:1/announce"))) {
            return client.parseResponse(BencodeParser.encode(dict));
        }
    }

    @Test
    void minIntervalIsReadFromTheTrackerResponse() throws Exception {
        AnnounceResponse response = parse(Map.of("interval", 1800L, "min interval", 120L,
                "peers", new byte[0]));

        assertThat(response.interval()).isEqualTo(1800);
        assertThat(response.minInterval()).isEqualTo(120);
    }

    @Test
    void minIntervalIsZeroWhenTheTrackerSendsNone() throws Exception {
        AnnounceResponse response = parse(Map.of("interval", 900L, "peers", new byte[0]));

        assertThat(response.minInterval()).isZero();
    }
}
