package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.support.TorrentFixture;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShareRepairTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private Path cache;
    private TorrentFile torrent;
    private Path downloaded;

    @BeforeEach
    void setUp() throws Exception {
        byte[] key = PrivateShareFiles.newKey();
        Path root = Files.createDirectories(tempDir.resolve("album"));
        byte[] video = new byte[PrivateCipher.CHUNK * 3 + 100];
        new Random(1).nextBytes(video);
        Files.write(root.resolve("clip.mp4"), video);
        cache = PrivateShareFiles.encrypt(root, Files.createDirectories(tempDir.resolve("cache")), key, () -> false)
                .folder();
        TorrentFixture fixture = TorrentFixture.fromFolder(Files.createDirectories(tempDir.resolve("t")), cache, PIECE,
                "http://127.0.0.1:9/announce");
        torrent = fixture.torrent;
        downloaded = cache; // the folder as the torrent describes it
    }

    @Test
    void theChunkOfAFileMapsToTheTorrentPiecesThatHoldIt() {
        // the manifest file comes first in the torrent, so file 1 starts after it
        long manifestSize = torrent.files().get(0).length();
        List<Integer> chunk0 = ShareRepair.piecesOfChunk(torrent, PrivateShareFiles.storedName(1), 1, 0);
        List<Integer> chunk1 = ShareRepair.piecesOfChunk(torrent, PrivateShareFiles.storedName(1), 1, 1);

        int firstByte = (int) manifestSize;
        assertThat(chunk0.get(0)).isEqualTo(firstByte / PIECE);
        long chunk1First = manifestSize + PrivateCipher.CHUNK + PrivateCipher.TAG;
        assertThat(chunk1.get(0)).isEqualTo((int) (chunk1First / PIECE));
        assertThat(chunk1).isSorted().doesNotHaveDuplicates();
        assertThat(ShareRepair.piecesOfChunk(torrent, "no-such-file", 9, 0)).isEmpty();
        assertThat(ShareRepair.piecesOfChunk(torrent, PrivateShareFiles.storedName(1), 1, 99)).isEmpty();
    }

    @Test
    void aPieceThatWasChangedOnDiskIsFoundAndTheOthersAreNot() throws Exception {
        List<Integer> chunk1 = ShareRepair.piecesOfChunk(torrent, PrivateShareFiles.storedName(1), 1, 1);
        assertThat(ShareRepair.damagedPieces(torrent, downloaded, chunk1)).as("nothing is wrong yet").isEmpty();

        long manifestSize = torrent.files().get(0).length();
        try (RandomAccessFile file = new RandomAccessFile(
                downloaded.resolve(PrivateShareFiles.storedName(1)).toFile(), "rw")) {
            file.seek(PrivateCipher.CHUNK + PrivateCipher.TAG + 5);
            int b = file.read();
            file.seek(PrivateCipher.CHUNK + PrivateCipher.TAG + 5);
            file.write(b ^ 0xff);
        }
        int hit = (int) ((manifestSize + PrivateCipher.CHUNK + PrivateCipher.TAG + 5) / PIECE);

        assertThat(ShareRepair.damagedPieces(torrent, downloaded, chunk1)).containsExactly(hit);
        assertThat(ShareRepair.damagedPieces(torrent, downloaded,
                ShareRepair.piecesOfChunk(torrent, PrivateShareFiles.storedName(1), 1, 2))).as("a chunk further on is fine")
                .isEmpty();
    }

    @Test
    void aMissingFileCountsAsDamaged() throws Exception {
        Files.delete(downloaded.resolve(PrivateShareFiles.storedName(1)));

        assertThat(ShareRepair.damagedPieces(torrent, downloaded,
                ShareRepair.piecesOfChunk(torrent, PrivateShareFiles.storedName(1), 1, 0))).isNotEmpty();
    }

    @Test
    void badPiecesOnDiskStopTheDownloadAndForgetItsStateSoTheNextStartFetchesThemAgain() throws Exception {
        Path state = Files.writeString(tempDir.resolve("x.state"), "complete");
        try (RandomAccessFile file = new RandomAccessFile(
                downloaded.resolve(PrivateShareFiles.storedName(1)).toFile(), "rw")) {
            file.seek(PrivateCipher.CHUNK + PrivateCipher.TAG + 5);
            file.write(0x5a);
            file.seek(PrivateCipher.CHUNK + PrivateCipher.TAG + 6);
            file.write(0xa5);
        }
        boolean[] stopped = {false};

        boolean scheduled = ShareReceiver.scheduleRepair(torrent, downloaded,
                new PrivateCipher.AuthenticationException("bad", 1, 1), state, () -> stopped[0] = true);

        assertThat(scheduled).isTrue();
        assertThat(stopped[0]).isTrue();
        assertThat(state).doesNotExist();
    }

    @Test
    void whenThePiecesOnDiskAreFineTheSendersDataWasBadAndNothingIsDownloadedAgain() throws Exception {
        Path state = Files.writeString(tempDir.resolve("y.state"), "complete");
        boolean[] stopped = {false};

        boolean scheduled = ShareReceiver.scheduleRepair(torrent, downloaded,
                new PrivateCipher.AuthenticationException("bad", 1, 1), state, () -> stopped[0] = true);

        assertThat(scheduled).isFalse();
        assertThat(stopped[0]).isFalse();
        assertThat(state).exists();
        assertThat(ShareReceiver.scheduleRepair(torrent, downloaded, new PrivateCipher.AuthenticationException("cut off"),
                state, () -> stopped[0] = true)).as("no chunk to blame").isFalse();
    }
}
