package com.example.jtorrent.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.example.jtorrent.streaming.StreamProgress;
import com.example.jtorrent.support.DiskStreamSource;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A 10-piece file: what is on disk becomes ranges for the seek bar and a percentage for "buffering". */
class StreamProgressTest {

    private static final int PIECE = 16_384;

    @Test
    void estimateCountsOnlyMissingPiecesFromNewPositionAndRequiresRate() throws Exception {
        StreamProgress progress = progress();
        source.complete(8);
        assertThat(progress.bufferSeconds(7L * PIECE, 8, PIECE)).isEqualTo(2);
        assertThat(progress.bufferSeconds(7L * PIECE, 8, 0)).isZero();
        source.complete(9);
        assertThat(progress.bufferSeconds(7L * PIECE, 8, 3L * PIECE)).isOne();
        assertThat(progress.bufferSeconds(8L * PIECE, 8, PIECE)).isZero();
    }

    @Test
    void theReasonForWaitingIsAboutTheFirstMissingPiece() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 10, PIECE,
                "http://127.0.0.1:9/announce");
        source = new DiskStreamSource(fixture, tempDir.resolve("dl"));
        java.util.concurrent.atomic.AtomicBoolean alone = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.Set<Integer> offered = new java.util.HashSet<>(java.util.Set.of(3));
        var view = org.mockito.Mockito.spy((com.example.jtorrent.streaming.StreamSource) source);
        org.mockito.Mockito.doAnswer(i -> alone.get()).when(view).waitingForPeers();
        org.mockito.Mockito.doAnswer(i -> offered.contains((Integer) i.getArgument(0))).when(view).offered(
                org.mockito.ArgumentMatchers.anyInt());
        StreamProgress progress = new StreamProgress(view, 0);

        assertThat(progress.waitingFor(2L * PIECE, 8)).as("nobody has piece 2").isEqualTo("pieces");
        source.complete(2);
        assertThat(progress.waitingFor(2L * PIECE, 8)).as("piece 3 can be asked for").isNull();
        alone.set(true);
        assertThat(progress.waitingFor(2L * PIECE, 8)).isEqualTo("peers");
        source.completeAll();
        assertThat(progress.waitingFor(2L * PIECE, 8)).as("all there").isNull();
        assertThat(progress.waitingFor(-1, 8)).isNull();
    }

    @TempDir
    Path tempDir;

    private DiskStreamSource source;

    @AfterEach
    void tearDown() throws Exception {
        if (source != null) {
            source.close();
        }
    }

    private StreamProgress progress() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 10, PIECE,
                "http://127.0.0.1:9/announce");
        source = new DiskStreamSource(fixture, tempDir.resolve("dl"));
        return new StreamProgress(source, 0);
    }

    @Test
    void separateRunsOfDownloadedPiecesAreSeparateRangesAndTouchingPiecesAreOne() throws Exception {
        StreamProgress progress = progress();
        for (int piece : new int[] {0, 1, 2, 5, 9}) {
            source.complete(piece);
        }

        List<double[]> ranges = progress.downloadedFractions();

        assertThat(ranges).hasSize(3);
        assertThat(ranges.get(0)[0]).isEqualTo(0.0);
        assertThat(ranges.get(0)[1]).isCloseTo(0.3, within(1e-9));
        assertThat(ranges.get(1)[0]).isCloseTo(0.5, within(1e-9));
        assertThat(ranges.get(1)[1]).isCloseTo(0.6, within(1e-9));
        assertThat(ranges.get(2)[1]).isCloseTo(1.0, within(1e-9));
        assertThat(progress.fractionComplete()).isCloseTo(0.5, within(1e-9));
    }

    @Test
    void nothingDownloadedGivesNoRangesAndEverythingGivesOne() throws Exception {
        StreamProgress progress = progress();
        assertThat(progress.downloadedFractions()).isEmpty();
        assertThat(progress.fractionComplete()).isZero();

        source.completeAll();

        assertThat(progress.downloadedFractions()).hasSize(1);
        assertThat(progress.fractionComplete()).isCloseTo(1.0, within(1e-9));
    }

    @Test
    void thePercentageIsTheShareOfTheNextPiecesThatAreThere() throws Exception {
        StreamProgress progress = progress();
        source.complete(4);
        source.complete(5);

        assertThat(progress.percentReady(4L * PIECE + 10, 4)).as("pieces 4 to 7, two of four").isEqualTo(50);
        assertThat(progress.percentReady(0, 4)).as("pieces 0 to 3, none").isZero();
        assertThat(progress.percentReady(4L * PIECE, 2)).isEqualTo(100);
        assertThat(progress.percentReady(9L * PIECE, 8)).as("the window stops at the end of the file").isZero();
        assertThat(progress.percentReady(1L << 40, 4)).as("past the end counts as the last piece").isZero();
    }
}
