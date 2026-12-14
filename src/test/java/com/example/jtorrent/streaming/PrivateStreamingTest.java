package com.example.jtorrent.streaming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.share.PrivateCipher;
import com.example.jtorrent.share.PrivateShareFiles;
import com.example.jtorrent.support.DiskStreamSource;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A private share can be played before it has finished downloading: ranges of the plaintext, from encrypted pieces. */
@Timeout(60)
class PrivateStreamingTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private byte[] key;
    private byte[] video;
    private byte[] note;
    private TorrentFixture fixture;
    private DiskStreamSource source;
    private StreamingManager manager;

    @BeforeEach
    void setUp() throws Exception {
        key = PrivateShareFiles.newKey();
        video = new byte[PrivateCipher.CHUNK * 4 + 777];
        new Random(3).nextBytes(video);
        note = "hello from the sender".getBytes();
        Path root = Files.createDirectories(tempDir.resolve("album"));
        Files.write(root.resolve("clip.mp4"), video);
        Files.write(root.resolve("note.txt"), note);
        PrivateShareFiles.Encrypted encrypted = PrivateShareFiles.encrypt(root, Files.createDirectories(tempDir.resolve("cache")),
                key, () -> false);
        fixture = TorrentFixture.fromFolder(Files.createDirectories(tempDir.resolve("torrent")), encrypted.folder(), PIECE,
                "http://127.0.0.1:9/announce");
        source = new DiskStreamSource(fixture, tempDir.resolve("downloads"));
        manager = new StreamingManager(0);
        manager.setReadTimeoutMillis(300);
    }

    @AfterEach
    void tearDown() throws Exception {
        manager.stop();
        source.close();
    }

    @Test
    void rangesOfThePlaintextComeBackWhenTheEncryptedPiecesAreThere() throws Exception {
        source.completeAll();
        // files come back in the manifest's order, which is the order the sender walked them: clip.mp4, note.txt
        StreamingManager.StreamingSession clip = manager.startPrivateStreaming("h", source, key, 1);
        StreamingManager.StreamingSession text = manager.startPrivateStreaming("h", source, key, 2);

        assertThat(clip.getFileSize()).isEqualTo(video.length);
        assertThat(clip.getFileName()).isEqualTo("clip.mp4");
        int from = PrivateCipher.CHUNK * 2 - 30;
        assertThat(clip.readData(from, 100)).isEqualTo(Arrays.copyOfRange(video, from, from + 100));
        assertThat(clip.readData(video.length - 10, 50)).isEqualTo(Arrays.copyOfRange(video, video.length - 10, video.length));
        assertThat(text.readData(0, 100)).isEqualTo(note);
    }

    @Test
    void onlyThePiecesThatHoldTheRangeAreWaitedFor() throws Exception {
        // the manifest and the first chunk of the clip are downloaded, the rest of it is not
        int[] manifest = pieces(0, Long.MAX_VALUE);
        int[] start = pieces(1, PrivateCipher.CHUNK + PrivateCipher.TAG);
        for (int piece = manifest[0]; piece <= manifest[1]; piece++) {
            source.complete(piece);
        }
        for (int piece = start[0]; piece <= start[1]; piece++) {
            source.complete(piece);
        }
        StreamingManager.StreamingSession clip = manager.startPrivateStreaming("h", source, key, 1);

        assertThat(clip.readData(0, 1_000)).isEqualTo(Arrays.copyOfRange(video, 0, 1_000));
        assertThatThrownBy(() -> clip.readData(video.length - 100, 100)).as("the end has not been downloaded")
                .isInstanceOf(TimeoutException.class);
    }

    @Test
    void aWrongKeyShowsNothing() throws Exception {
        source.completeAll();
        byte[] wrong = PrivateShareFiles.newKey();
        StreamingManager.StreamingSession clip = manager.startPrivateStreaming("h", source, wrong, 1);

        assertThat(clip.getFileSize()).as("the manifest cannot be read").isEqualTo(-1);
        assertThatThrownBy(() -> clip.readData(0, 10)).isInstanceOf(PrivateCipher.AuthenticationException.class);
    }

    /** The first and last torrent piece holding the first {@code bytes} bytes of the stored file with this number. */
    private int[] pieces(int number, long bytes) {
        long start = 0;
        for (com.example.jtorrent.parser.FileEntry entry : fixture.torrent.files()) {
            String last = entry.pathComponents().get(entry.pathComponents().size() - 1);
            if (last.equals(PrivateShareFiles.storedName(number))) {
                long end = start + Math.min(entry.length(), bytes) - 1;
                return new int[] {(int) (start / PIECE), (int) (end / PIECE)};
            }
            start += entry.length();
        }
        throw new IllegalStateException("no such file");
    }
}
