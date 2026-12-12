package com.example.jtorrent.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.parser.PathSanitizer.TargetOs;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A torrent comes from strangers: its file paths are made safe where they are read, for the system they land on. */
class TorrentFilePathSafetyTest {

    private static void put(ByteArrayOutputStream out, String text) throws Exception {
        out.write(text.getBytes(StandardCharsets.UTF_8));
    }

    private static void string(ByteArrayOutputStream out, String text) throws Exception {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        put(out, bytes.length + ":");
        out.write(bytes);
    }

    /** The info dictionary of a multi-file torrent with these paths, 5 bytes per file. */
    private static byte[] info(String name, List<List<String>> paths) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put(out, "d5:filesl");
        for (List<String> path : paths) {
            put(out, "d6:lengthi5e4:pathl");
            for (String part : path) {
                string(out, part);
            }
            put(out, "ee");
        }
        put(out, "e4:name");
        string(out, name);
        long total = 5L * paths.size();
        put(out, "12:piece lengthi16384e6:pieces");
        int pieces = (int) Math.max(1, (total + 16383) / 16384);
        put(out, (pieces * 20) + ":");
        out.write(new byte[pieces * 20]);
        put(out, "e");
        return out.toByteArray();
    }

    private static byte[] torrent(String name, List<List<String>> paths) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put(out, "d4:info");
        out.write(info(name, paths));
        put(out, "e");
        return out.toByteArray();
    }

    @Test
    void aPathThatGoesUpIsRefusedWhenAFileIsParsed() throws Exception {
        byte[] hostile = torrent("album", List.of(List.of("ok.bin"), List.of("..", "..", "evil.sh")));

        assertThatThrownBy(() -> TorrentFile.parse(hostile, TargetOs.LINUX)).isInstanceOf(BencodeException.class)
                .hasMessageContaining("unsafe");
    }

    @Test
    void aPathThatGoesUpIsRefusedWhenMetadataArrivesFromAPeer() throws Exception {
        byte[] hostile = info("album", List.of(List.of("a", "..", "..", "evil.sh")));

        assertThatThrownBy(() -> TorrentFile.parseInfoDict(hostile, List.<URI>of(), TargetOs.LINUX))
                .isInstanceOf(BencodeException.class).hasMessageContaining("unsafe");
    }

    @Test
    void forWindowsTheNamesAreMadeSafeTheOriginalsAreKeptAndTheInfoHashIsUntouched() throws Exception {
        byte[] data = torrent("album", List.of(List.of("CON", "a:b.txt"), List.of("ok.bin")));

        TorrentFile windows = TorrentFile.parse(data, TargetOs.WINDOWS);
        TorrentFile linux = TorrentFile.parse(data, TargetOs.LINUX);

        assertThat(windows.files().get(0).path()).isEqualTo("_CON/a_b.txt");
        assertThat(windows.files().get(0).originalPath()).isEqualTo("CON/a:b.txt");
        assertThat(windows.files().get(1).path()).isEqualTo("ok.bin");
        assertThat(windows.pathMapping()).containsExactly(java.util.Map.entry("CON/a:b.txt", "_CON/a_b.txt"));
        assertThat(linux.files().get(0).path()).isEqualTo("CON/a:b.txt");
        assertThat(linux.pathMapping()).isEmpty();
        assertThat(windows.infoHash()).as("the hash is of the bytes as sent").isEqualTo(linux.infoHash());
    }

    @Test
    void aSingleFileTorrentNamedLikeADeviceIsRenamedToo() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put(out, "d4:infod6:lengthi5e4:name3:NUL12:piece lengthi16384e6:pieces20:");
        out.write(new byte[20]);
        put(out, "ee");

        TorrentFile torrent = TorrentFile.parse(out.toByteArray(), TargetOs.WINDOWS);

        assertThat(torrent.files().get(0).path()).isEqualTo("_NUL");
    }
}
