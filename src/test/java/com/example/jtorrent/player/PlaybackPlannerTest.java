package com.example.jtorrent.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.support.DiskStreamSource;
import com.example.jtorrent.support.Mp4Builder;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.streaming.StreamingManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The player waits for pieces that only arrive when the downloader is asked for them: the order of the asks matters. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PlaybackPlannerTest {

    private static final int PIECE = 65_536;

    @TempDir
    Path tempDir;

    private DiskStreamSource source;
    private StreamingManager manager;
    private final List<Integer> arrivalOrder = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        if (manager != null) {
            manager.stop();
        }
        if (source != null) {
            source.close();
        }
    }

    private StreamingManager.StreamingSession open(String name, byte[] file) throws Exception {
        Path folder = Files.createDirectories(tempDir.resolve("share"));
        Files.write(folder.resolve(name), file);
        TorrentFixture fixture = TorrentFixture.fromFolder(Files.createDirectories(tempDir.resolve("t")), folder, PIECE,
                "http://127.0.0.1:9/announce");
        source = new DiskStreamSource(fixture, tempDir.resolve("dl"));
        manager = new StreamingManager(0);
        return manager.startStreaming("aa", source, 0);
    }

    @Test
    void stoppingWhileTheFirstPiecesAreFetchedEndsTheReadAndLeavesNoPriorityBehind() throws Exception {
        StreamingManager.StreamingSession stream = open("movie.mkv", new byte[40 * PIECE]);
        CompletableFuture<Void> opening = stream.beginOpening();
        CompletableFuture<Throwable> planning = CompletableFuture.supplyAsync(() ->
                org.assertj.core.api.Assertions.catchThrowable(() -> PlaybackPlanner.prepare(stream, "movie.mkv")));
        assertThat(source.awaitWaiter(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(source.lastPriority().isEmpty()).isFalse();

        stream.abandonOpening(opening);

        assertThat(planning.get(3, java.util.concurrent.TimeUnit.SECONDS)).isInstanceOf(java.io.IOException.class);
        assertThat(source.lastPriority().isEmpty()).as("nothing is fetched first any more").isTrue();
        stream.endOpening(opening);
        source.completeAll();
        assertThat(stream.readData(0, 10)).as("others can still read the file").hasSize(10);
    }

    @Test
    void theStreamsOfARemovedDownloadStopAndItsReturnIsReadFromTheNewOne() throws Exception {
        StreamingManager.StreamingSession old = open("movie.mkv", new byte[4 * PIECE]);

        manager.stopStreaming("AA");

        assertThat(manager.getSession("aa", 0)).isNull();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> old.readData(0, 10))
                .isInstanceOf(IllegalStateException.class);
        assertThat(manager.startStreaming("aa", source, 0)).isNotSameAs(old);
    }

    /** The downloader: it fetches the pieces the streaming layer asks for first, and nothing else. */
    private void downloadWhatIsAskedFor(CompletableFuture<?> until) {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(5)).until(() -> {
            BitSet wanted = source.lastPriority();
            for (int piece = wanted.nextSetBit(0); piece >= 0; piece = wanted.nextSetBit(piece + 1)) {
                if (!source.pieceManager().getPieceState(piece).equals(com.example.jtorrent.storage.PieceState.COMPLETE)) {
                    source.complete(piece);
                    arrivalOrder.add(piece);
                }
            }
            return until.isDone();
        });
    }

    @Test
    void anMp4WithItsIndexAtTheEndHasTheEndFetchedBeforeTheMiddleAndTheStartIsThereToo() throws Exception {
        // an index of 2 MB (30 pieces): reading its first box header cannot fetch all of it by look-ahead
        byte[] file = Mp4Builder.indexAtEnd(3_000_000, 2_000_000);
        StreamingManager.StreamingSession stream = open("movie.mp4", file);
        int lastPiece = (file.length - 1) / PIECE;
        int middle = lastPiece / 2;

        CompletableFuture<PlaybackPlanner.Plan> planning = CompletableFuture.supplyAsync(() -> {
            try {
                return PlaybackPlanner.prepare(stream, "movie.mp4");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        downloadWhatIsAskedFor(planning);

        PlaybackPlanner.Plan plan = planning.get();
        assertThat(plan.mp4()).isTrue();
        assertThat(plan.indexAtEnd()).isTrue();
        assertThat(plan.indexOffset()).isEqualTo(file.length - 2_000_008);
        assertThat(source.pieceManager().getPieceState(lastPiece)).isEqualTo(com.example.jtorrent.storage.PieceState.COMPLETE);
        assertThat(source.pieceManager().getPieceState(0)).isEqualTo(com.example.jtorrent.storage.PieceState.COMPLETE);
        assertThat(source.pieceManager().getPieceState(middle)).as("the media in the middle was not fetched")
                .isNotEqualTo(com.example.jtorrent.storage.PieceState.COMPLETE);
        int firstOfIndex = (int) (plan.indexOffset() / PIECE);
        // reading the first box header asks for a few pieces ahead of it; the rest of the start comes after the index
        int beyondTheLookahead = 12;
        assertThat(arrivalOrder.indexOf(firstOfIndex)).as("the index arrived before the rest of the start")
                .isLessThan(arrivalOrder.indexOf(beyondTheLookahead));
    }

    @Test
    void anMp4WithItsIndexFirstDoesNotFetchTheEnd() throws Exception {
        byte[] file = Mp4Builder.indexFirst(3_000_000, 200_000);
        StreamingManager.StreamingSession stream = open("movie.mp4", file);
        int lastPiece = (file.length - 1) / PIECE;

        CompletableFuture<PlaybackPlanner.Plan> planning = CompletableFuture.supplyAsync(() -> {
            try {
                return PlaybackPlanner.prepare(stream, "movie.mp4");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        downloadWhatIsAskedFor(planning);

        assertThat(planning.get().indexAtEnd()).isFalse();
        assertThat(source.pieceManager().getPieceState(lastPiece)).isNotEqualTo(com.example.jtorrent.storage.PieceState.COMPLETE);
    }

    @Test
    void aFileThatIsNotAnMp4OnlyGetsItsStartFetched() throws Exception {
        byte[] file = new byte[4_000_000];
        new java.util.Random(3).nextBytes(file);
        StreamingManager.StreamingSession stream = open("movie.mkv", file);

        CompletableFuture<PlaybackPlanner.Plan> planning = CompletableFuture.supplyAsync(() -> {
            try {
                return PlaybackPlanner.prepare(stream, "movie.mkv");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        downloadWhatIsAskedFor(planning);

        assertThat(planning.get().mp4()).isFalse();
        assertThat(arrivalOrder).contains(0).doesNotContain((file.length - 1) / PIECE);
    }
}
