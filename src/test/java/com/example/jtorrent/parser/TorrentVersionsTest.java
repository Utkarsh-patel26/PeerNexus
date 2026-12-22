package com.example.jtorrent.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.dht.MagnetLink;
import com.example.jtorrent.storage.FilePieceMap;
import com.example.jtorrent.storage.FilePriority;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** v1, hybrid and v2-only torrents made by libtorrent 2.1.3, with the hashes it gave for them. */
@Timeout(60)
class TorrentVersionsTest {

    private static final String HYBRID = "5efddb4b4b361542af6ff098308d624460a4086c";
    private static final String HYBRID_V2 = "12200d7f5ae84001d4af6dc01779275b034d63e8e64a30781b407e0b99271a735c84";
    private static final Map<String, Integer> PACK = Map.of("a.bin", 40000, "sub/b.bin", 20000, "sub/c.bin", 20000,
            "z.txt", 5);

    @TempDir
    Path temporary;

    private static byte[] fixture(String name) throws Exception {
        return Files.readAllBytes(Path.of("src/test/resources/torrents-v2", name + ".torrent"));
    }

    /** What the generator put in a file of this size. */
    private static byte[] content(int size) {
        byte[] bytes = new byte[size];
        for (long i = 0; i < size; i++) {
            bytes[(int) i] = (byte) (i * i * 31 + i / 7 + size);
        }
        return bytes;
    }

    private static byte[] payload(TorrentFile torrent) {
        var all = new ByteArrayOutputStream();
        for (FileEntry file : torrent.files()) {
            all.writeBytes(file.isPadding() ? new byte[(int) file.length()] : content((int) file.length()));
        }
        return all.toByteArray();
    }

    @Test
    void theV1HashesMatchTheReferenceImplementation() throws Exception {
        assertThat(TorrentFile.parse(fixture("v1-multi")).infoHashHex())
                .isEqualTo("7eac7c189a962b6252f3efc99427ef19d8a2a8a5");
        assertThat(TorrentFile.parse(fixture("hybrid-single")).infoHashHex())
                .isEqualTo("d25ba2cfa3ac82fb38fa8f8fda842e98526513d6");
        TorrentFile hybrid = TorrentFile.parse(fixture("hybrid-multi"));
        assertThat(hybrid.infoHashHex()).isEqualTo(HYBRID);
        assertThat(hybrid.files().stream().filter(FileEntry::isPadding)).hasSize(4);
    }

    @ParameterizedTest
    @ValueSource(strings = {"v2-multi", "v2-single"})
    void aV2OnlyTorrentIsRefusedByName(String name) throws Exception {
        byte[] torrent = fixture(name);
        assertThatThrownBy(() -> TorrentFile.parse(torrent)).isInstanceOf(BencodeException.class)
                .hasMessageContaining("v2-only");
    }

    @Test
    void aHybridMagnetUsesItsV1HashInEitherOrderAndAV2OnlyOneIsRefused() {
        String v1 = "xt=urn:btih:" + HYBRID;
        String v2 = "xt=urn:btmh:" + HYBRID_V2;
        assertThat(MagnetLink.parse("magnet:?" + v1 + "&" + v2 + "&dn=pack").getInfoHashHex()).isEqualTo(HYBRID);
        assertThat(MagnetLink.parse("magnet:?" + v2 + "&" + v1).getInfoHashHex()).isEqualTo(HYBRID);
        assertThatThrownBy(() -> MagnetLink.parse("magnet:?" + v2 + "&dn=pack"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("v2-only");
    }

    @Test
    void aDamagedHybridOrAnUnknownVersionIsRefused() throws Exception {
        String text = new String(fixture("hybrid-multi"), StandardCharsets.ISO_8859_1);
        // the file tree comes first, so this changes the v2 length only
        for (String[] damage : new String[][] {{"i40000e", "i40001e"}, {"5:a.bin", "5:b.bin"},
                {"12:meta versioni2e", "12:meta versioni3e"}}) {
            assertThat(text).contains(damage[0]);
            byte[] damaged = text.replaceFirst(damage[0], damage[1]).getBytes(StandardCharsets.ISO_8859_1);
            assertThatThrownBy(() -> TorrentFile.parse(damaged)).isInstanceOf(BencodeException.class)
                    .hasMessageMatching("Damaged hybrid torrent.*|Unsupported torrent version: 3");
        }
    }

    @Test
    void paddingDoesNotMakeASkippedFileDownload() throws Exception {
        TorrentFile hybrid = TorrentFile.parse(fixture("hybrid-multi"));
        FilePriority[] priorities = new FilePriority[hybrid.files().size()];
        java.util.Arrays.fill(priorities, FilePriority.NORMAL);
        priorities[0] = FilePriority.SKIP;
        // a.bin and its padding fill the first three pieces exactly
        assertThat(FilePieceMap.pieceLevels(hybrid, priorities)).startsWith(0, 0, 0, 2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"v1-multi", "hybrid-multi"})
    void theFilesArriveExactlyAndPaddingIsNotSaved(String name) throws Exception {
        TorrentFile torrent = TorrentFile.parse(fixture(name));
        Config config = new Config();
        config.setPort(TorrentFixture.freePort());
        config.setListenAddress("127.0.0.1");
        config.setTransport("tcp");
        config.setStateDirectory(temporary.resolve("state").toString());
        config.setDhtEnabled(false);
        config.setLsdEnabled(false);
        config.setUpnpEnabled(false);
        config.setSeedAfterComplete(false);
        TorrentSessionManager manager = new TorrentSessionManager(config);
        try (FakeHttpTracker tracker = new FakeHttpTracker();
                FakeSeeder seeder = new FakeSeeder(torrent.infoHash(), payload(torrent), torrent.pieceLength())) {
            tracker.returningPeers(seeder.address());
            // the fixtures name no tracker; adding one outside the info dictionary leaves the hash as it is
            String url = tracker.announceUrl();
            var file = new ByteArrayOutputStream();
            file.writeBytes(("d8:announce" + url.length() + ":" + url).getBytes(StandardCharsets.UTF_8));
            file.writeBytes("4:info".getBytes(StandardCharsets.UTF_8));
            file.writeBytes(torrent.infoBytes());
            file.write('e');
            Path source = Files.write(temporary.resolve("pack.torrent"), file.toByteArray());
            Path output = Files.createDirectory(temporary.resolve("out"));
            String hash = manager.addTorrent(source.toString(), output.toString());
            assertThat(hash).isEqualTo(torrent.infoHashHex());
            manager.startTorrent(hash);
            TorrentSession session = manager.getSession(hash);
            await().atMost(Duration.ofSeconds(20)).until(() -> session.isComplete() && !session.isRunning());

            Path root = output.resolve("pack");
            List<String> stored;
            try (Stream<Path> walk = Files.walk(root)) {
                stored = walk.filter(Files::isRegularFile)
                        .map(path -> root.relativize(path).toString().replace('\\', '/')).toList();
            }
            assertThat(stored).containsExactlyInAnyOrderElementsOf(PACK.keySet());
            for (var expected : PACK.entrySet()) {
                assertThat(Files.readAllBytes(root.resolve(expected.getKey()))).isEqualTo(content(expected.getValue()));
            }
            // reading it back for a check needs the padding too
            int valid = await().atMost(Duration.ofSeconds(10)) // refused (-1) until the session has shut down
                    .until(session::forceRecheck, pieces -> pieces != -1);
            assertThat(valid).isEqualTo(torrent.pieceCount());
        } finally {
            manager.shutdown();
        }
    }
}
