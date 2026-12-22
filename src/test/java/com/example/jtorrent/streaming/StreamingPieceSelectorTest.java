package com.example.jtorrent.streaming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** File positions to pieces for the multi-file layout: file 0 [0,40000), file 1 [40000,65000), file 2 [65000,75000). */
class StreamingPieceSelectorTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    private TorrentFixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                new long[] {40_000, 25_000, 10_000}, PIECE, "http://127.0.0.1:9/announce");
    }

    @Test
    void aFilesFirstAndLastPieceAreWhereItsBytesStartAndEnd() {
        StreamingPieceSelector file0 = new StreamingPieceSelector(fixture.torrent, 0, 0);
        StreamingPieceSelector file1 = new StreamingPieceSelector(fixture.torrent, 1, 0);
        StreamingPieceSelector file2 = new StreamingPieceSelector(fixture.torrent, 2, 0);

        assertThat(file0.firstPiece()).isZero();
        assertThat(file0.lastPiece()).isEqualTo(2);
        assertThat(file1.firstPiece()).as("40000 / 16384").isEqualTo(2);
        assertThat(file1.lastPiece()).as("64999 / 16384").isEqualTo(3);
        assertThat(file2.firstPiece()).isEqualTo(3);
        assertThat(file2.lastPiece()).isEqualTo(4);
        assertThat(file1.fileStart()).isEqualTo(40_000);
        assertThat(file1.fileLength()).isEqualTo(25_000);
    }

    @Test
    void piecesForARangeCoverExactlyTheBytesRead() {
        StreamingPieceSelector file1 = new StreamingPieceSelector(fixture.torrent, 1, 0);

        assertThat(file1.piecesFor(0, 10).stream().boxed()).containsExactly(2);
        assertThat(file1.piecesFor(9_100, 300).stream().boxed()).as("crosses the boundary at torrent byte 49152")
                .containsExactly(2, 3);
        assertThat(file1.piecesFor(0, 25_000).stream().boxed()).containsExactly(2, 3);
        assertThat(file1.piecesFor(5, 0).isEmpty()).isTrue();
    }

    @Test
    void theLookaheadFollowsTheNeededPiecesButNeverPastTheFile() {
        StreamingPieceSelector file0 = new StreamingPieceSelector(fixture.torrent, 0, 1);
        StreamingPieceSelector wide = new StreamingPieceSelector(fixture.torrent, 0, 50);

        assertThat(file0.priorityFor(0, 10).stream().boxed()).containsExactly(0, 1);
        assertThat(wide.priorityFor(0, 10).stream().boxed()).as("file 0 ends in piece 2").containsExactly(0, 1, 2);
        assertThat(wide.priorityFor(39_000, 10).stream().boxed()).containsExactly(2);
    }

    @Test
    void anUnknownFileIsRejected() {
        assertThatThrownBy(() -> new StreamingPieceSelector(fixture.torrent, 3, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamingPieceSelector(fixture.torrent, -1, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static BitSet window(int first) {
        BitSet set = new BitSet();
        set.set(first, first + 50); // five minutes of a two hour film in 1200 pieces
        return set;
    }

    @Test
    void jumpsThroughAFilmDropTheOldPlaceButReadingOnAndJumpsToSavedPartsDoNot() {
        BitSet have = new BitSet();
        int minute = 10;
        int[] minutes = {0, 10, 60, 65, 63, 90, 120, 10};
        for (int i = 1; i < minutes.length; i++) {
            assertThat(StreamingPieceSelector.jumped(window(minutes[i - 1] * minute), window(minutes[i] * minute), have::get))
                    .as("%d to %d", minutes[i - 1], minutes[i]).isTrue();
        }
        assertThat(StreamingPieceSelector.jumped(window(600), window(603), have::get)).as("a skip inside the window").isTrue();

        have.set(600, 640);
        assertThat(StreamingPieceSelector.jumped(window(600), window(603), have::get)).as("reading on").isFalse();
        assertThat(StreamingPieceSelector.jumped(window(600), window(639), have::get)).as("at the edge of the buffer").isFalse();
        assertThat(StreamingPieceSelector.jumped(window(900), window(600), have::get)).as("back to a saved part").isFalse();
        assertThat(StreamingPieceSelector.jumped(window(900), window(638), have::get)).as("nearly at its end").isTrue();
    }
}
