package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code POST /api/torrents {"torrentBase64": ...}}: a .torrent file picked or dropped in the browser. */
@Timeout(60)
class TorrentControllerUploadTest {

    @TempDir
    Path tempDir;

    private TorrentSessionManager sessions;
    private TorrentController controller;
    private Path state;

    @BeforeEach
    void setUp() throws Exception {
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setDhtEnabled(false);
        state = Files.createDirectories(tempDir.resolve("state"));
        config.setStateDirectory(state.toString());
        sessions = new TorrentSessionManager(config);
        controller = new TorrentController(sessions);
    }

    @AfterEach
    void tearDown() {
        sessions.shutdown();
    }

    private Map<String, Object> post(String torrentBase64) {
        return JsonResponse.parse(controller.add("{\"torrentBase64\": \"" + torrentBase64 + "\", \"outputDir\": \""
                + tempDir.resolve("out").toString().replace("\\", "\\\\") + "\"}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aTorrentFileSentAsBase64IsAddedAndKeptSoItSurvivesARestart() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(tempDir, 4, 16384, "http://127.0.0.1:1/announce");
        String encoded = Base64.getEncoder().encodeToString(Files.readAllBytes(fixture.torrentPath));

        Map<String, Object> envelope = post(encoded);

        assertThat(envelope.get("success")).isEqualTo(true);
        String hash = (String) ((Map<String, Object>) envelope.get("data")).get("hash");
        assertThat(sessions.getSession(hash)).isNotNull();
        try (var files = Files.list(state.resolve("uploads"))) {
            assertThat(files.map(p -> p.getFileName().toString())).containsExactly(hash + ".torrent");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void withChooseFilesTheTorrentWaitsForTheChoiceAndConfirmingLetsItGo() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(tempDir, 4, 16384, "http://127.0.0.1:1/announce");
        String encoded = Base64.getEncoder().encodeToString(Files.readAllBytes(fixture.torrentPath));

        Map<String, Object> envelope = JsonResponse.parse(controller.add("{\"torrentBase64\": \"" + encoded
                + "\", \"chooseFiles\": true, \"outputDir\": \"" + tempDir.resolve("out").toString().replace("\\", "\\\\") + "\"}"));

        assertThat(envelope.get("success")).isEqualTo(true);
        String hash = (String) ((Map<String, Object>) envelope.get("data")).get("hash");
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20))
                .until(() -> sessions.getSession(hash).isAwaitingFileSelection());
        sessions.getSession(hash).confirmFileSelection();
    }

    @Test
    void duplicateWithDifferentTrackerCannotReplaceSavedMetadata() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(tempDir, 4, 16384, "http://127.0.0.1:1/announce");
        byte[] original = Files.readAllBytes(fixture.torrentPath);
        var added = post(Base64.getEncoder().encodeToString(original));
        String hash = (String) ((Map<?, ?>) added.get("data")).get("hash");
        var charset = java.nio.charset.StandardCharsets.ISO_8859_1;
        byte[] changed = new String(original, charset).replace(":1/announce", ":2/announce").getBytes(charset);
        assertThat(changed).isNotEqualTo(original);
        var duplicate = post(Base64.getEncoder().encodeToString(changed));
        assertThat(duplicate.get("success")).isEqualTo(false);
        assertThat(duplicate.toString()).contains("already");
        assertThat(Files.readAllBytes(state.resolve("uploads").resolve(hash + ".torrent"))).isEqualTo(original);
        assertThat(sessions.getAllSessions()).hasSize(1);
    }

    @Test
    void somethingThatIsNotATorrentIsAnErrorAndLeavesNothingBehind() throws Exception {
        Map<String, Object> envelope = post(Base64.getEncoder().encodeToString("not a torrent".getBytes()));

        assertThat(envelope.get("success")).isEqualTo(false);
        assertThat(sessions.getAllSessions()).isEmpty();
        assertThat(Files.exists(state.resolve("uploads"))).isFalse();
    }

    @Test
    void textThatIsNotBase64IsAnErrorWithTheReason() {
        Map<String, Object> envelope = post("***");

        assertThat(envelope.get("success")).isEqualTo(false);
        assertThat((String) envelope.get("error")).containsIgnoringCase("base64");
    }

    @Test
    void aFileOfMoreThanFourMegabytesIsRefused() {
        Map<String, Object> envelope = post(Base64.getEncoder().encodeToString(new byte[5 * 1024 * 1024]));

        assertThat(envelope.get("success")).isEqualTo(false);
        assertThat((String) envelope.get("error")).containsIgnoringCase("large");
    }
}
