package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Sharing one video file with a room, and making it playable in a browser with FFmpeg when it is not. */
@Timeout(60)
class MovieServiceTest {

    @TempDir
    Path tempDir;

    private Path downloads;
    private Path elsewhere;
    private MovieService movies;

    private static List<String> fake() {
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), "com.example.jtorrent.watchparty.FakeFfmpeg");
    }

    @BeforeEach
    void setUp() throws Exception {
        downloads = Files.createDirectory(tempDir.resolve("downloads"));
        elsewhere = Files.createDirectory(tempDir.resolve("elsewhere"));
        movies = new MovieService(() -> List.of(downloads), () -> fake());
    }

    private Path video(Path dir, String name) throws Exception {
        return Files.write(dir.resolve(name), "not really a video".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aVideoInsideTheDownloadsFolderIsSharedAndGetsAToken() throws Exception {
        Path file = video(downloads, "Film.mp4");

        MovieService.Shared shared = movies.share("room1", file.toString());

        assertThat(shared.token()).hasSizeGreaterThanOrEqualTo(24).matches("[A-Za-z0-9_-]+");
        assertThat(shared.name()).isEqualTo("Film.mp4");
        assertThat(movies.byToken(shared.token())).contains(shared);
        assertThat(movies.byRoom("room1")).contains(shared);
    }

    @Test
    void aFileOutsideTheAllowedFoldersIsRefusedEvenWithDotDotInThePath() throws Exception {
        Path outside = video(elsewhere, "Secret.mp4");
        Path sneaky = downloads.resolve("..").resolve("elsewhere").resolve("Secret.mp4");

        assertThatThrownBy(() -> movies.share("r", outside.toString())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("downloads or shared folders");
        assertThatThrownBy(() -> movies.share("r", sneaky.toString())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("downloads or shared folders");
    }

    @Test
    void thingsThatAreNotVideosAreRefused() throws Exception {
        video(downloads, "notes.txt");
        Files.createDirectory(downloads.resolve("Folder.mp4"));

        assertThatThrownBy(() -> movies.share("r", downloads.resolve("notes.txt").toString()))
                .hasMessageContaining("not a video");
        assertThatThrownBy(() -> movies.share("r", downloads.resolve("Folder.mp4").toString()))
                .hasMessageContaining("not a file");
        assertThatThrownBy(() -> movies.share("r", downloads.resolve("missing.mp4").toString()))
                .hasMessageContaining("not a file");
        assertThatThrownBy(() -> movies.share("r", " ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sharingAgainInTheSameRoomReplacesTheMovieAndTheOldLinkStopsWorking() throws Exception {
        MovieService.Shared first = movies.share("room1", video(downloads, "One.mp4").toString());
        MovieService.Shared second = movies.share("room1", video(downloads, "Two.mkv").toString());

        assertThat(second.token()).isNotEqualTo(first.token());
        assertThat(movies.byToken(first.token())).isEmpty();
        assertThat(movies.byRoom("room1")).contains(second);
    }

    @Test
    void stoppingEndsTheLinkAndOtherRoomsAreUntouched() throws Exception {
        MovieService.Shared a = movies.share("a", video(downloads, "A.mp4").toString());
        MovieService.Shared b = movies.share("b", video(downloads, "B.mp4").toString());

        movies.stop("a");

        assertThat(movies.byToken(a.token())).isEmpty();
        assertThat(movies.byToken(b.token())).contains(b);
        movies.stop("nothing here");
    }

    @Test
    void aLinkExpiresAfterItsTime() throws Exception {
        long[] now = {1_000};
        MovieService timed = new MovieService(() -> List.of(downloads), () -> fake(), () -> now[0]);
        MovieService.Shared shared = timed.share("r", video(downloads, "T.mp4").toString());

        now[0] += MovieService.LINK_MILLIS - 1;
        assertThat(timed.byToken(shared.token())).isPresent();
        now[0] += 2;
        assertThat(timed.byToken(shared.token())).isEmpty();
    }

    @Test
    void ffmpegIsAskedToMakeAStreamableMp4FromTheRightPlaceOnTheFile() throws Exception {
        MovieService.Shared shared = movies.share("r", video(downloads, "Film.mkv").toString());

        try (InputStream in = movies.transcode(shared, 90.5)) {
            String said = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(said).startsWith("FAKEMP4 ").contains("-ss 90.5").contains("-i " + shared.file())
                    .contains("libx264").contains("aac").contains("frag_keyframe").endsWith("pipe:1");
        }
    }

    @Test
    void closingTheStreamStopsFfmpeg() throws Exception {
        MovieService forever = new MovieService(() -> List.of(downloads), () -> {
            java.util.ArrayList<String> command = new java.util.ArrayList<>(fake());
            command.add("-forever");
            return command;
        });
        MovieService.Shared shared = forever.share("r", video(downloads, "Long.mkv").toString());

        InputStream in = forever.transcode(shared, 0);
        assertThat(in.read()).isGreaterThanOrEqualTo(0);
        in.close();

        Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).until(() -> forever.runningProcesses() == 0);
    }

    @Test
    void aFailingFfmpegGivesAClearErrorWithWhatItSaid() throws Exception {
        MovieService failing = new MovieService(() -> List.of(downloads), () -> {
            java.util.ArrayList<String> command = new java.util.ArrayList<>(fake());
            command.add("-fail");
            return command;
        });
        MovieService.Shared shared = failing.share("r", video(downloads, "Bad.mkv").toString());

        try (InputStream in = failing.transcode(shared, 0)) {
            assertThat(in.readAllBytes()).isEmpty();
        }
        Awaitility.await().atMost(java.time.Duration.ofSeconds(20))
                .until(() -> failing.lastFfmpegError().contains("no such codec"));
    }

    @Test
    void withoutFfmpegTranscodingIsAnErrorThatSaysSo() throws Exception {
        MovieService none = new MovieService(() -> List.of(downloads), () -> null);
        MovieService.Shared shared = none.share("r", video(downloads, "Film.mkv").toString());

        assertThat(none.canTranscode()).isFalse();
        assertThatThrownBy(() -> none.transcode(shared, 0)).hasMessageContaining("FFmpeg");
    }

    @Test
    void subtitlesAreConvertedKeptWithTheMovieAndForgottenWhenItStops() throws Exception {
        Path film = video(downloads, "Film.mp4");
        Path srt = Files.writeString(downloads.resolve("Film.srt"), "1\n00:00:01,000 --> 00:00:02,000\nHi\n");
        MovieService.Shared shared = movies.share("room", film.toString());

        String vtt = movies.shareSubtitles("room", srt.toString());

        assertThat(vtt).startsWith("WEBVTT").contains("00:00:01.000 --> 00:00:02.000");
        assertThat(movies.subtitles(shared.token())).contains(vtt);
        movies.stop("room");
        assertThat(movies.subtitles(shared.token())).isEmpty();
    }

    @Test
    void subtitlesNeedAMovieAnAllowedFolderTheRightTypeAndASaneSize() throws Exception {
        Path film = video(downloads, "Film.mp4");
        Path txt = Files.writeString(downloads.resolve("notes.txt"), "x");
        Path big = Files.write(downloads.resolve("Big.srt"), new byte[2 * 1024 * 1024 + 1]);
        Path outside = Files.writeString(elsewhere.resolve("Other.srt"), "x");

        assertThatThrownBy(() -> movies.shareSubtitles("room", txt.toString())).hasMessageContaining("Share a movie first");
        movies.share("room", film.toString());
        assertThatThrownBy(() -> movies.shareSubtitles("room", outside.toString())).hasMessageContaining("downloads or shared");
        assertThatThrownBy(() -> movies.shareSubtitles("room", txt.toString())).hasMessageContaining(".srt or .vtt");
        assertThatThrownBy(() -> movies.shareSubtitles("room", big.toString())).hasMessageContaining("too big");
        assertThatThrownBy(() -> movies.shareSubtitles("room", " ")).isInstanceOf(IllegalArgumentException.class);
    }
}
