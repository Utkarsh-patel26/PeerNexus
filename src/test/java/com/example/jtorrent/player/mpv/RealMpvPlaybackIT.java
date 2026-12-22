package com.example.jtorrent.player.mpv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.player.PlaybackSession;
import com.example.jtorrent.player.PlayerEvent;
import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.storage.PieceState;
import com.example.jtorrent.streaming.StreamingManager;
import com.example.jtorrent.support.DiskStreamSource;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.BitSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * The real mpv, driven by the real backend over its real IPC (a named pipe on Windows, a Unix socket elsewhere),
 * playing a file that is "downloading": a simulated downloader hands over only the pieces the stream asks for first, so
 * the test shows that a seek moves the downloader, that playback waits for data, and that the times are exact.
 *
 * <p>
 * It is not part of the default run: CI installs mpv and runs it with
 * {@code -Dit.includes=**}{@code /RealMpvPlaybackIT.java}; on a computer with mpv it runs the same way (it finds mpv
 * through {@code PEERNEXUS_MPV} or the PATH). Without mpv it fails, it is never skipped.
 */
@Timeout(value = 240, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RealMpvPlaybackIT {

    private static final int PIECE = 16_384;
    private static final List<String> HEADLESS = List.of("--vo=null", "--ao=null", "--no-config");

    @TempDir
    Path tempDir;

    private Path mpv() {
        Optional<Path> found = MpvLauncher.find("");
        assertThat(found).as("mpv must be installed (CI installs it) or named by PEERNEXUS_MPV").isPresent();
        return found.get();
    }

    /** Make a 6 second test video with mpv's own encoder, so that no other program is needed. */
    private Path makeVideo(Path mpv) throws Exception {
        return makeVideo(mpv, "duration=6:size=160x120:rate=10", "200k");
    }

    private Path makeVideo(Path mpv, String picture, String bitrate) throws Exception {
        Path folder = Files.createDirectories(tempDir.resolve("share"));
        Path video = folder.resolve("test.mkv");
        Process process = new ProcessBuilder(mpv.toString(), "av://lavfi:testsrc=" + picture,
                "--no-config", "--o=" + video, "--of=matroska", "--ovc=mpeg4", "--ovcopts=b=" + bitrate, "--really-quiet")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("mpv encodes the test video").isTrue();
        assertThat(process.exitValue()).isZero();
        assertThat(Files.size(video)).isGreaterThan(20_000);
        return video;
    }

    @Test
    void playbackSeekingBufferingAndTimesWorkAgainstTheRealMpvWhileTheFileIsStillDownloading() throws Exception {
        Path mpv = mpv();
        Path video = makeVideo(mpv);
        TorrentFixture fixture = TorrentFixture.fromFolder(Files.createDirectories(tempDir.resolve("t")),
                video.getParent(), PIECE, "http://127.0.0.1:9/announce");
        try (DiskStreamSource source = new DiskStreamSource(fixture, tempDir.resolve("dl"))) {
            StreamingManager streaming = new StreamingManager(0);
            streaming.start();
            AtomicBoolean downloading = new AtomicBoolean(true);
            // the simulated downloader: only the pieces that are asked for first, and slowly
            Thread downloader = new Thread(() -> {
                try {
                    while (downloading.get()) {
                        BitSet wanted = source.lastPriority();
                        for (int piece = wanted.nextSetBit(0); piece >= 0; piece = wanted.nextSetBit(piece + 1)) {
                            if (source.pieceManager().getPieceState(piece) != PieceState.COMPLETE) {
                                source.complete(piece);
                            }
                        }
                        java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L);
                    }
                } catch (Exception e) {
                    // the test is over
                }
            }, "simulated-downloader");
            downloader.setDaemon(true);
            downloader.start();
            MpvBackend backend = MpvLauncher.launch(new MpvLauncher.Options(mpv, 0, "PeerNexus test", false, HEADLESS),
                    MpvBackend.Timeouts.normal());
            List<PlayerEvent> events = new CopyOnWriteArrayList<>();
            backend.subscribe(events::add);
            StreamingManager.StreamingSession stream = streaming.startStreaming("aa", source, 0);
            String url = "http://127.0.0.1:" + streaming.getPort() + "/stream/aa/0";
            try (PlaybackSession session = new PlaybackSession(stream, backend, url, "test.mkv", List.of())) {
                session.start();
                assertThat(backend.state()).isEqualTo(PlayerState.PAUSED);
                await().atMost(Duration.ofSeconds(20)).until(() -> backend.durationMillis() > 0);
                assertThat(backend.durationMillis()).as("a 6 s video").isBetween(5_500L, 6_500L);

                session.play();
                await().atMost(Duration.ofSeconds(30)).until(() -> backend.state() == PlayerState.PLAYING
                        && backend.positionMillis() > 300);

                // a seek asks the downloader for the pieces there first and lands on the exact time
                session.seekAndPlay(4_000);
                BitSet priority = source.lastPriority();
                int target = (int) (fixture.content.length * 4_000L / backend.durationMillis()) / PIECE;
                assertThat(priority.get(target) || source.pieceManager().getPieceState(target) == PieceState.COMPLETE)
                        .as("the pieces at 4 s were asked for (or are in)").isTrue();
                assertThat(backend.positionMillis()).as("started at the time asked for").isBetween(3_900L, 4_900L);
                assertThat(backend.state()).isEqualTo(PlayerState.PLAYING);

                session.pause();
                await().atMost(Duration.ofSeconds(10)).until(() -> backend.state() == PlayerState.PAUSED);
                long paused = backend.positionMillis();
                session.seek(1_500);
                await().atMost(Duration.ofSeconds(20)).until(() -> Math.abs(backend.positionMillis() - 1_500) < 100);
                assertThat(backend.state()).as("a seek keeps the pause").isEqualTo(PlayerState.PAUSED);
                assertThat(paused).isGreaterThan(3_900L);

                backend.setSpeed(2.0);
                backend.setVolume(50);
                await().atMost(Duration.ofSeconds(10)).until(() -> events.contains(new PlayerEvent.SpeedChanged(2.0)));
                await().atMost(Duration.ofSeconds(10)).until(() -> events.contains(new PlayerEvent.VolumeChanged(50)));

                PlaybackSession.Status status = session.status();
                assertThat(status.durationMillis()).isPositive();
                assertThat(status.downloaded()).as("some of the file is on disk").isNotEmpty();

                // playing to the end is reported
                session.seekAndPlay(backend.durationMillis() - 700);
                await().atMost(Duration.ofSeconds(60)).until(() -> backend.state() == PlayerState.ENDED);
                assertThat(events).anyMatch(e -> e instanceof PlayerEvent.Ended);
            } finally {
                downloading.set(false);
                streaming.stop();
            }
        }
    }

    /** A film of 130 minutes and someone who cannot decide: 10, 60, 65, 90, 120 and back to 10 minutes. */
    @Test
    void jumpingThroughALongFilmEndsAtTheLastPlaceAndTheDownloadLeavesTheOthersAlone() throws Exception {
        Path mpv = mpv();
        Path video = makeVideo(mpv, "duration=7800:size=160x120:rate=1", "8k");
        TorrentFixture fixture = TorrentFixture.fromFolder(Files.createDirectories(tempDir.resolve("t")),
                video.getParent(), PIECE, "http://127.0.0.1:9/announce");
        int pieceCount = fixture.torrent.pieceCount();
        assertThat(pieceCount).as("enough pieces to tell the places apart").isGreaterThan(200);
        try (DiskStreamSource source = new DiskStreamSource(fixture, tempDir.resolve("dl"))) {
            StreamingManager streaming = new StreamingManager(0);
            streaming.start();
            AtomicBoolean downloading = new AtomicBoolean(true);
            List<Integer> arrived = new CopyOnWriteArrayList<>();
            Thread downloader = new Thread(() -> {
                try {
                    while (downloading.get()) { // one piece at a time: the first missing one of those asked for
                        BitSet wanted = source.lastPriority();
                        for (int piece = wanted.nextSetBit(0); piece >= 0; piece = wanted.nextSetBit(piece + 1)) {
                            if (source.pieceManager().getPieceState(piece) != PieceState.COMPLETE) {
                                source.complete(piece);
                                arrived.add(piece);
                                break;
                            }
                        }
                        java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L);
                    }
                } catch (Exception e) {
                    // the test is over
                }
            }, "simulated-downloader");
            downloader.setDaemon(true);
            downloader.start();
            MpvBackend backend = MpvLauncher.launch(new MpvLauncher.Options(mpv, 0, "PeerNexus test", false, HEADLESS),
                    MpvBackend.Timeouts.normal());
            StreamingManager.StreamingSession stream = streaming.startStreaming("aa", source, 0);
            String url = "http://127.0.0.1:" + streaming.getPort() + "/stream/aa/0";
            try (PlaybackSession session = new PlaybackSession(stream, backend, url, "test.mkv", List.of())) {
                session.start();
                await().atMost(Duration.ofSeconds(20)).until(() -> backend.durationMillis() > 7_000_000);
                session.play();
                await().atMost(Duration.ofSeconds(30)).until(() -> backend.positionMillis() > 300);

                for (int minute : new int[] {10, 60, 65, 90, 120, 10}) {
                    session.seek(minute * 60_000L);
                    assertThat(backend.positionMillis()).as("the place asked for is shown at once")
                            .isBetween(minute * 60_000L, minute * 60_000L + 5_000);
                }
                int before = arrived.size();
                await().atMost(Duration.ofSeconds(30)).until(() -> backend.state() == PlayerState.PLAYING
                        && !backend.isBuffering() && backend.positionMillis() > 601_000);
                assertThat(backend.positionMillis()).isLessThan(630_000);

                List<Integer> after = List.copyOf(arrived.subList(before, arrived.size()));
                int tenth = pieceCount * 10 / 130;
                int twentieth = pieceCount * 25 / 130;
                System.out.printf("REAL MPV JUMPS: %d pieces, 10 min is piece %d, arrived after the last jump: %s%n",
                        pieceCount, tenth, after);
                long elsewhere = after.stream().filter(piece -> piece > twentieth && piece < pieceCount - 5).count();
                assertThat(elsewhere).as("pieces of the places that were left").isLessThanOrEqualTo(5);

                // the buffer grows past the playhead: five minutes of film are about 5/130 of the pieces
                await().atMost(Duration.ofSeconds(20)).until(() -> java.util.stream.IntStream
                        .rangeClosed(tenth + 1, tenth + pieceCount * 5 / 130 - 1)
                        .allMatch(piece -> source.pieceManager().getPieceState(piece) == PieceState.COMPLETE));
            } finally {
                downloading.set(false);
                streaming.stop();
            }
        }
    }

    @Test
    void anUnplayableFileIsReportedByMpvAsAFailedLoadAndMpvCanOpenAnotherFile() throws Exception {
        Path mpv = mpv();
        Path good = makeVideo(mpv);
        Path bad = tempDir.resolve("bad.mkv");
        Files.write(bad, new byte[5_000]);
        MpvBackend backend = MpvLauncher.launch(new MpvLauncher.Options(mpv, 0, "PeerNexus test", false, HEADLESS),
                MpvBackend.Timeouts.normal());
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> backend.load(bad.toUri().toString(), 0))
                    .isInstanceOf(com.example.jtorrent.player.PlayerException.class);
            assertThat(backend.state()).isEqualTo(PlayerState.IDLE);

            backend.load(good.toUri().toString(), 0);

            assertThat(backend.state()).isEqualTo(PlayerState.PAUSED);
        } finally {
            backend.close();
        }
    }
}
