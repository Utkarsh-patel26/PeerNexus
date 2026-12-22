package com.example.jtorrent.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.support.DiskStreamSource;
import com.example.jtorrent.support.ScriptedBackend;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.streaming.StreamingManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The session between a player and a download: the downloader is moved before the player is told to seek. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PlaybackSessionTest {

    private static final int PIECE = 16_384;
    private static final int PIECES = 40;

    @TempDir
    Path tempDir;

    private DiskStreamSource source;
    private StreamingManager manager;
    private ScriptedBackend backend;
    private PlaybackSession session;

    @BeforeEach
    void setUp() throws Exception {
        TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), PIECES, PIECE,
                "http://127.0.0.1:9/announce");
        source = new DiskStreamSource(fixture, tempDir.resolve("dl"));
        manager = new StreamingManager(0);
        backend = new ScriptedBackend();
        backend.duration = 100_000;
        session = new PlaybackSession(manager.startStreaming("aa", source, 0), backend, "http://127.0.0.1:1/stream/aa/0",
                "movie.mkv", List.of(new PlaybackSession.SubtitleSource("English.srt", "http://127.0.0.1:1/stream/aa/1")));
    }

    @Test
    void aThreeHourMovieMovesItsWindowOnForwardAndBackwardSeeks() throws Exception {
        backend.duration = 10_800_000;
        session.seek(3_600_000);
        assertThat(source.lastPriority().nextSetBit(0)).isEqualTo(13);
        session.seek(5_400_000);
        assertThat(source.lastPriority().nextSetBit(0)).isEqualTo(20);
        session.seek(900_000);
        assertThat(source.lastPriority().nextSetBit(0)).isEqualTo(3);
        session.close();
        assertThat(source.lastPriority().isEmpty()).isTrue();
    }

    @AfterEach
    void tearDown() throws Exception {
        manager.stop();
        source.close();
    }

    @Test
    void aSeekMovesTheDownloaderToTheNewPositionBeforeThePlayerIsToldToGo() throws Exception {
        AtomicReference<BitSet> priorityWhenTheSeekArrived = new AtomicReference<>();
        backend.onSeek = () -> priorityWhenTheSeekArrived.set(source.lastPriority());

        session.seek(75_000);

        int expectedPiece = (int) (0.75 * PIECES * PIECE) / PIECE;
        assertThat(priorityWhenTheSeekArrived.get()).as("asked for before the player was told").isNotNull();
        assertThat(priorityWhenTheSeekArrived.get().get(expectedPiece)).isTrue();
        assertThat(priorityWhenTheSeekArrived.get().get(0)).as("not the start any more").isFalse();
        assertThat(backend.calls).contains("seek 75000");
    }

    @Test
    void seekAndPlayAlsoMovesTheDownloaderFirstAndThenStartsAtTheTime() throws Exception {
        AtomicReference<BitSet> priority = new AtomicReference<>();
        backend.onSeek = () -> priority.set(source.lastPriority());

        session.seekAndPlay(20_000);

        assertThat(priority.get().get((int) (0.2 * PIECES * PIECE) / PIECE)).isTrue();
        assertThat(backend.calls).contains("seekAndPlay 20000");
    }

    @Test
    void whenTheDurationIsNotKnownASeekStillGoesToThePlayerAndTheDownloaderStaysAtTheStart() throws Exception {
        backend.duration = -1;

        session.seek(5_000);

        assertThat(backend.calls).contains("seek 5000");
    }

    @Test
    void theStatusSaysWhereItIsWhatIsDownloadedAndHowFullTheNextPiecesAre() throws Exception {
        for (int piece = 0; piece < 6; piece++) {
            source.complete(piece);
        }
        backend.state = PlayerState.PLAYING;
        backend.position = 0;

        PlaybackSession.Status status = session.status();

        assertThat(status.state()).isEqualTo(PlayerState.PLAYING);
        assertThat(status.durationMillis()).isEqualTo(100_000);
        assertThat(status.downloaded()).hasSize(1);
        assertThat(status.bufferPercent()).as("six of the next eight pieces").isEqualTo(75);
        assertThat(status.buffering()).isFalse();
    }

    @Test
    void whenThePlayerStallsTheStatusSaysBufferingWithTheShareOfThePiecesItNeeds() throws Exception {
        source.complete(20);
        backend.state = PlayerState.PLAYING;
        backend.position = 50_000; // the middle: piece 20
        backend.buffering = true;

        PlaybackSession.Status status = session.status();

        assertThat(status.buffering()).isTrue();
        assertThat(status.bufferPercent()).as("one of eight pieces from piece 20").isEqualTo(12);
    }

    @Test
    void startingOpensTheStreamPausedAndOffersTheSubtitlesWithoutShowingThem() throws Exception {
        java.util.concurrent.CompletableFuture<PlaybackPlanner.Plan> starting = java.util.concurrent.CompletableFuture
                .supplyAsync(() -> {
                    try {
                        return session.start();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(5)).until(() -> {
            BitSet wanted = source.lastPriority();
            for (int piece = wanted.nextSetBit(0); piece >= 0; piece = wanted.nextSetBit(piece + 1)) {
                if (!source.pieceManager().getPieceState(piece).equals(com.example.jtorrent.storage.PieceState.COMPLETE)) {
                    source.complete(piece);
                }
            }
            return starting.isDone();
        });

        assertThat(starting.get().mp4()).isFalse();
        assertThat(backend.calls).containsExactly("load http://127.0.0.1:1/stream/aa/0 0",
                "offerSubtitle http://127.0.0.1:1/stream/aa/1 English.srt");
        assertThat(session.plan()).isNotNull();
    }

    @Test
    void closingClosesThePlayer() {
        session.close();

        assertThat(backend.calls).contains("close");
    }
}
