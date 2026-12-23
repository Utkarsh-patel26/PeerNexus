package com.example.jtorrent.streaming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.support.DiskStreamSource;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reading real bytes of a file in a multi-file torrent: file offset to piece to block, across piece and file
 * boundaries, waiting only for the pieces needed.
 *
 * <p>
 * Layout: pieces of 16384 bytes; file 0 = bytes [0, 40000), file 1 = [40000, 65000), file 2 = [65000, 75000) of the
 * torrent. File 1 therefore starts inside piece 2 and ends inside piece 3, and shares both with its neighbours.
 */
@Timeout(60)
class StreamingReadTest {

    private static final int PIECE = 16384;
    private static final long[] FILES = {40_000, 25_000, 10_000};

    @TempDir
    Path tempDir;

    private TorrentFixture fixture;
    private DiskStreamSource source;
    private StreamingManager manager;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    @BeforeEach
    void setUp() throws Exception {
        fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")), FILES, PIECE,
                "http://127.0.0.1:9/announce");
        source = new DiskStreamSource(fixture, tempDir.resolve("downloads"));
        manager = new StreamingManager(0);
    }

    @Test
    void newestPlayerRangeInterruptsOldWaitWithoutCancellingTheSharedPiece() throws Exception {
        var stream = manager.startStreaming("aa", source, 0);
        stream.playback(10_800_000);
        long first = stream.beginRange();
        var waiting = pool.submit(() -> stream.readRange(first, 0, 512));
        assertThat(source.awaitWaiter(5, TimeUnit.SECONDS)).isTrue();
        long forward = stream.beginRange();
        assertThatThrownBy(() -> waiting.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(java.io.IOException.class);
        source.complete(2);
        assertThat(stream.readRange(forward, 2L * PIECE, 512)).hasSize(512);
        assertThat(source.lastPriority().get(0)).isFalse();
        long back = stream.beginRange();
        source.complete(0);
        assertThat(stream.readRange(back, 0, 512)).hasSize(512);
        assertThatThrownBy(() -> stream.readRange(forward, 2L * PIECE, 512)).isInstanceOf(java.io.IOException.class);
        assertThat(source.lastPriority().get(0)).isTrue();
        stream.endPlayback();
        assertThat(source.lastPriority().isEmpty()).isTrue();
        assertThat(stream.beginRange()).isZero();
    }

    @Test
    void afterAJumpBackwardsThePieceThePlayerIsStuckOnDoesNotWaitForTheWholeNewPlace() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(tempDir, 40, 16_384, "http://127.0.0.1:9/announce");
        try (DiskStreamSource source = new DiskStreamSource(fixture, tempDir.resolve("back"));
                var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            StreamingManager streams = new StreamingManager(0);
            StreamingManager.StreamingSession stream = streams.startStreaming("aa", source, 0);
            stream.playback(60_000);
            long token = stream.beginRange();
            var stuck = pool.submit(() -> stream.readRange(token, 30 * 16_384L, 512));
            assertThat(source.awaitWaiter(5, TimeUnit.SECONDS)).isTrue();

            stream.prioritize(2 * 16_384L, 20 * 16_384);

            java.util.BitSet expected = new java.util.BitSet();
            expected.set(2);
            expected.set(30);
            assertThat(source.lastPriority()).as("one piece of the new place, then the one mpv waits for").isEqualTo(expected);
            source.complete(30);
            stuck.get(5, TimeUnit.SECONDS);
            assertThat(source.lastPriority().get(2, 22).cardinality()).as("then the new place").isEqualTo(20);
        }
    }

    /** mpv acts on a seek only when the read it is in returns: without its piece it would stay where it is for ever. */
    @Test
    void aSeekKeepsTheReadThePlayerIsBlockedOnAliveButDoesNotLetItTakeTheWindowBack() throws Exception {
        var stream = manager.startStreaming("aa", source, 0);
        stream.playback(10_800_000);
        long token = stream.beginRange();
        var blocked = pool.submit(() -> stream.readRange(token, 0, 512));
        assertThat(source.awaitWaiter(5, TimeUnit.SECONDS)).isTrue();

        stream.prioritize(2L * PIECE, 512);
        assertThat(source.lastPriority()).as("the blocked read and the new place").isEqualTo(BitSet.valueOf(new long[] {0b101}));
        source.complete(0);
        assertThat(blocked.get(5, TimeUnit.SECONDS)).hasSize(512);
        assertThat(source.lastPriority().nextSetBit(0)).as("then only the new place").isEqualTo(2);

        var goingOn = pool.submit(() -> stream.readRange(token, PIECE, 512));
        org.awaitility.Awaitility.await().until(() -> source.lastPriority().get(1));
        assertThat(source.lastPriority().get(2)).as("the new place stays wanted").isTrue();
        assertThat(stream.bufferOffset()).isEqualTo(2L * PIECE);

        long there = stream.beginRange();
        assertThatThrownBy(() -> goingOn.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(java.io.IOException.class);
        source.complete(2);
        assertThat(stream.readRange(there, 2L * PIECE, 512)).hasSize(512);
        assertThat(source.lastPriority().get(1)).isFalse();
    }

    @Test
    void ordinaryWorkResumesAfterTheWindowIsVerified() throws Exception {
        BitSet window = new BitSet();
        window.set(2, 4);
        source.pieceManager().setPlaybackWindow(window);
        assertThat(source.pieceManager().fillingPlaybackWindow()).isTrue();
        source.complete(2);
        assertThat(source.pieceManager().fillingPlaybackWindow()).isTrue();
        source.complete(3);
        assertThat(source.pieceManager().fillingPlaybackWindow()).isFalse();
    }

    @AfterEach
    void tearDown() throws Exception {
        pool.shutdownNow();
        manager.stop();
        source.close();
    }

    private byte[] expected(int file, long offset, int length) {
        long start = 0;
        for (int i = 0; i < file; i++) {
            start += FILES[i];
        }
        return Arrays.copyOfRange(fixture.content, (int) (start + offset), (int) (start + offset + length));
    }

    @Test
    void theFixtureReallyStraddlesPiecesAndFiles() {
        assertThat(fixture.torrent.files()).hasSize(3);
        assertThat(fixture.torrent.pieces()).hasSize(5);
        assertThat(fixture.content).hasSize(75_000);
    }

    @Test
    void wholeFilesAreByteIdenticalWhenEveryPieceIsComplete() throws Exception {
        source.completeAll();
        for (int file = 0; file < FILES.length; file++) {
            manager.startStreaming("abc", source, file);

            byte[] bytes = manager.readData("abc", file, 0, (int) FILES[file]);

            assertThat(bytes).as("file %d", file).isEqualTo(expected(file, 0, (int) FILES[file]));
        }
    }

    @Test
    void aReadAcrossAPieceBoundaryInsideAFileIsByteIdentical() throws Exception {
        source.completeAll();
        manager.startStreaming("abc", source, 1);

        // file 1 offset 9152 is torrent byte 49152 = the start of piece 3
        byte[] bytes = manager.readData("abc", 1, 9_100, 300);

        assertThat(bytes).isEqualTo(expected(1, 9_100, 300));
    }

    @Test
    void aReadStartingAtTheFirstByteOfAFileThatBeginsInsideAPieceIsByteIdentical() throws Exception {
        source.completeAll();
        manager.startStreaming("abc", source, 1);

        assertThat(manager.readData("abc", 1, 0, 50)).isEqualTo(expected(1, 0, 50));
        assertThat(manager.readData("abc", 1, 24_950, 50)).as("last bytes of file 1, inside piece 3")
                .isEqualTo(expected(1, 24_950, 50));
    }

    @Test
    void aReadIsClampedToTheEndOfItsFileAndNeverLeaksIntoTheNextFile() throws Exception {
        source.completeAll();
        manager.startStreaming("abc", source, 0);

        byte[] bytes = manager.readData("abc", 0, 39_990, 500);

        assertThat(bytes).hasSize(10).isEqualTo(expected(0, 39_990, 10));
        assertThat(manager.readData("abc", 0, 40_000, 10)).as("at EOF").isEmpty();
        assertThat(manager.readData("abc", 0, 5, 0)).isEmpty();
        assertThatThrownBy(() -> manager.readData("abc", 0, -1, 10)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aReadOnAnIncompletePieceBlocksUntilThatPieceCompletes() throws Exception {
        for (int piece : new int[] {0, 1, 2, 4}) {
            source.complete(piece);
        }
        manager.startStreaming("abc", source, 1);

        // file 1 offset 20000 is torrent byte 60000, inside piece 3 which is not complete
        CompletableFuture<byte[]> read = CompletableFuture.supplyAsync(() -> {
            try {
                return manager.readData("abc", 1, 20_000, 100);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, pool);
        assertThat(source.awaitWaiter(10, TimeUnit.SECONDS)).as("the read is waiting for piece 3").isTrue();
        assertThat(read).as("blocked while piece 3 is missing").isNotDone();

        source.complete(3);

        assertThat(read.get(10, TimeUnit.SECONDS)).isEqualTo(expected(1, 20_000, 100));
    }

    @Test
    void aReadWaitsOnlyForThePiecesItNeedsNotForTheRestOfTheTorrent() throws Exception {
        source.complete(0);
        source.complete(1);
        manager.startStreaming("abc", source, 0);

        assertThat(manager.readData("abc", 0, 16_000, 1_000)).isEqualTo(expected(0, 16_000, 1_000));
    }

    @Test
    void aReadGivesUpWithATimeoutIfThePieceNeverArrives() throws Exception {
        manager.setReadTimeoutMillis(300);
        manager.startStreaming("abc", source, 2);

        assertThatThrownBy(() -> manager.readData("abc", 2, 0, 10)).isInstanceOf(TimeoutException.class);
    }

    @Test
    void theDownloaderIsAskedForTheNeededPiecesFirstThenAShortLookahead() throws Exception {
        source.complete(0);
        manager.startStreaming("abc", source, 0);
        CompletableFuture<byte[]> read = CompletableFuture.supplyAsync(() -> {
            try {
                return manager.readData("abc", 0, 20_000, 10);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, pool);
        assertThat(source.awaitWaiter(10, TimeUnit.SECONDS)).isTrue();

        BitSet priority = source.lastPriority();

        assertThat(priority.stream().boxed()).as("piece 1 holds byte 20000; lookahead stops at the file's last piece 2")
                .containsExactly(1, 2);
        source.complete(1);
        read.get(10, TimeUnit.SECONDS);
    }

    @Test
    void stoppingAStreamClearsThePriority() throws Exception {
        manager.startStreaming("abc", source, 1);
        CompletableFuture.runAsync(() -> {
            try {
                manager.readData("abc", 1, 0, 10);
            } catch (Exception ignored) {
                // timeout or stop
            }
        }, pool);
        assertThat(source.awaitWaiter(10, TimeUnit.SECONDS)).isTrue();
        assertThat(source.lastPriority().isEmpty()).isFalse();

        manager.stopStreaming("abc", 1);

        assertThat(source.lastPriority().isEmpty()).isTrue();
    }

    @Test
    void aFileSizeComesFromTheTorrentAndUnknownStreamsReportMinusOne() {
        manager.startStreaming("abc", source, 1);

        assertThat(manager.getFileSize("abc", 1)).isEqualTo(25_000);
        assertThat(manager.getFileSize("abc", 7)).isEqualTo(-1);
        assertThat(manager.getFileSize("nope", 0)).isEqualTo(-1);
    }

    @Test
    void streamsAreLookedUpByInfoHashRegardlessOfCase() {
        manager.startStreaming("ABCDEF", source, 0);

        assertThat(manager.getSession("abcdef", 0)).isNotNull();
    }
}
