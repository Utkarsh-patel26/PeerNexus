package com.example.jtorrent.player.mpv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.player.Track;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A file with two audio tracks and a subtitle track, in the real mpv: the tracks are listed, the audio and the subtitle
 * can be chosen, and choosing does not move the position (what "each person for themselves, in sync with the room"
 * rests on). CI installs mpv and ffmpeg and runs it with {@code -Dit.includes=**}{@code /*RealMpv*IT.java}; without
 * either it fails, it is never skipped.
 */
@Timeout(value = 180, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RealMpvTracksIT {

    private static final List<String> HEADLESS = List.of("--vo=null", "--ao=null", "--no-config");

    @TempDir
    Path tempDir;

    private static Optional<String> ffmpeg() {
        String named = System.getenv("PEERNEXUS_FFMPEG");
        for (String candidate : named == null || named.isBlank() ? new String[] {"ffmpeg"} : new String[] {named, "ffmpeg"}) {
            try {
                Process p = new ProcessBuilder(candidate, "-version").redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0) {
                    return Optional.of(candidate);
                }
            } catch (Exception e) {
                // not this one
            }
        }
        return Optional.empty();
    }

    @Test
    void twoAudioTracksAndASubtitleCanBeChosenWithoutMovingThePosition() throws Exception {
        Path mpv = MpvLauncher.find("").orElse(null);
        assertThat(mpv).as("mpv must be installed (CI installs it) or named by PEERNEXUS_MPV").isNotNull();
        String ffmpeg = ffmpeg().orElse(null);
        assertThat(ffmpeg).as("ffmpeg must be installed (CI installs it) or named by PEERNEXUS_FFMPEG").isNotNull();

        Path srt = tempDir.resolve("sub.srt");
        Files.writeString(srt, "1\n00:00:00,000 --> 00:00:05,000\nhello from the subtitle\n");
        Path movie = tempDir.resolve("two-audio.mkv");
        Process make = new ProcessBuilder(ffmpeg, "-y", "-loglevel", "error",
                "-f", "lavfi", "-i", "testsrc=duration=8:size=160x120:rate=10",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=8",
                "-f", "lavfi", "-i", "sine=frequency=880:duration=8",
                "-i", srt.toString(),
                "-map", "0:v", "-map", "1:a", "-map", "2:a", "-map", "3:s",
                "-c:v", "mpeg4", "-c:a", "aac", "-c:s", "srt",
                "-metadata:s:a:0", "language=eng", "-metadata:s:a:0", "title=Low",
                "-metadata:s:a:1", "language=hin", "-metadata:s:a:1", "title=High",
                "-metadata:s:s:0", "language=eng", movie.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertThat(make.waitFor(60, TimeUnit.SECONDS)).as("ffmpeg makes the test movie").isTrue();
        assertThat(make.exitValue()).isZero();

        MpvBackend backend = MpvLauncher.launch(new MpvLauncher.Options(mpv, 0, "PeerNexus tracks test", false, HEADLESS),
                MpvBackend.Timeouts.normal());
        try {
            backend.load(movie.toUri().toString(), 0);
            await().atMost(Duration.ofSeconds(20)).until(() -> backend.audioTracks().size() == 2);
            List<Track> audio = backend.audioTracks();
            assertThat(audio).extracting(Track::language).containsExactly("eng", "hin");
            assertThat(audio).extracting(Track::title).containsExactly("Low", "High");
            assertThat(audio.get(0).selected()).as("the first audio track is the default").isTrue();
            assertThat(backend.subtitleTracks()).hasSize(1);

            backend.play();
            await().atMost(Duration.ofSeconds(20)).until(() -> backend.positionMillis() > 800);
            backend.pause();
            await().atMost(Duration.ofSeconds(10)).until(() -> backend.state() == com.example.jtorrent.player.PlayerState.PAUSED);
            long before = backend.positionMillis();

            backend.selectAudio(audio.get(1).id());
            await().atMost(Duration.ofSeconds(10)).until(() -> {
                List<Track> now = backend.audioTracks();
                return now.size() == 2 && now.get(1).selected() && !now.get(0).selected();
            });
            assertThat(Math.abs(backend.positionMillis() - before)).as("changing the audio track does not move the position")
                    .isLessThan(150);

            backend.selectSubtitle(backend.subtitleTracks().get(0).id());
            await().atMost(Duration.ofSeconds(10)).until(() -> backend.subtitleTracks().get(0).selected());
            backend.selectSubtitle(-1);
            await().atMost(Duration.ofSeconds(10)).until(() -> !backend.subtitleTracks().get(0).selected());
            assertThat(Math.abs(backend.positionMillis() - before)).as("nor does the subtitle").isLessThan(150);
        } finally {
            backend.close();
        }
    }
}
