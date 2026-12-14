package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code POST /api/torrents {"link": ...}} starts receiving a share. */
@Timeout(60)
class TorrentControllerLinkTest {

    @TempDir
    Path tempDir;

    private TorrentSessionManager sessions;
    private TorrentController controller;

    @BeforeEach
    void setUp() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        config.setStateDirectory(Files.createDirectories(tempDir.resolve("state")).toString());
        sessions = new TorrentSessionManager(config);
        controller = new TorrentController(sessions);
    }

    @AfterEach
    void tearDown() {
        sessions.shutdown();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> post(String body) {
        return JsonResponse.parse(controller.add(body));
    }

    @Test
    void aShareLinkIsAcceptedAndTheTorrentIsListed() throws Exception {
        String link = ShareLink.of(new byte[20], new byte[32], List.<URI>of(), List.of("127.0.0.1:1"), "movie.mp4",
                1000, null).toPeerNexusUri();

        Map<String, Object> envelope = post("{\"link\": \"" + link + "\", \"outputDir\": \""
                + tempDir.resolve("out").toString().replace("\\", "\\\\") + "\"}");

        assertThat(envelope.get("success")).isEqualTo(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) envelope.get("data");
        assertThat(data.get("hash")).isEqualTo("0".repeat(40));
        assertThat(sessions.getSession("0".repeat(40))).isNotNull();
    }

    @Test
    void aMalformedLinkIsAnErrorWithTheReason() {
        Map<String, Object> envelope = post("{\"link\": \"https://example.com/x\"}");

        assertThat(envelope.get("success")).isEqualTo(false);
        assertThat(String.valueOf(envelope.get("error"))).contains("not a share link");
        assertThat(sessions.getAllSessions()).isEmpty();
    }

    @Test
    void aBodyWithNeitherInputNorLinkIsStillRefused() {
        assertThat(post("{}").get("success")).isEqualTo(false);
    }
}
