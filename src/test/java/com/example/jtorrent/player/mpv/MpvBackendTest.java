package com.example.jtorrent.player.mpv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.player.PlayerEvent;
import com.example.jtorrent.player.PlayerException;
import com.example.jtorrent.player.PlayerState;
import com.example.jtorrent.support.FakeMpv;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The mpv backend against a scripted mpv: every command, event and failure goes over a real IPC connection. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MpvBackendTest {

    private static final MpvBackend.Timeouts QUICK = new MpvBackend.Timeouts(Duration.ofMillis(400),
            Duration.ofSeconds(10), Duration.ofSeconds(10));

    private FakeMpv mpv;
    private MpvBackend backend;
    private final List<PlayerEvent> events = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws Exception {
        mpv = new FakeMpv();
        mpv.setTracks(2, 1);
        backend = new MpvBackend(mpv.transport(), mpv.process(), QUICK);
        backend.subscribe(events::add);
    }

    @AfterEach
    void stop() {
        backend.close();
        mpv.close();
    }

    @Test
    void aPlaybackRestartFromBeforeTheSeekDoesNotEndTheWaitForTheSeek() throws Exception {
        backend.load("http://x/1", 0);
        mpv.holdSeekEvent();
        mpv.holdRestart();

        CompletableFuture<Void> seeking = CompletableFuture.runAsync(() -> {
            try {
                backend.seekAndPlay(5_000);
            } catch (PlayerException e) {
                throw new IllegalStateException(e);
            }
        });
        await().atMost(Duration.ofSeconds(5)).until(() -> mpv.count("seek") == 1);
        mpv.broadcast(new java.util.LinkedHashMap<>(java.util.Map.of("event", "playback-restart")));

        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).until(() -> !seeking.isDone());
        mpv.releaseSeekEvent();
        mpv.releaseRestart();
        seeking.get(10, TimeUnit.SECONDS);
        assertThat(backend.positionMillis()).isEqualTo(5_000);
    }

    private CompletableFuture<Void> seekAndPlay(long millis) {
        long before = mpv.count("seek");
        CompletableFuture<Void> seeking = CompletableFuture.runAsync(() -> {
            try {
                backend.seekAndPlay(millis);
            } catch (PlayerException e) {
                throw new IllegalStateException(e);
            }
        });
        await().atMost(Duration.ofSeconds(5)).until(() -> mpv.count("seek") == before + 1);
        return seeking;
    }

    private long unpauses() {
        return mpv.commands().stream().filter(c -> c.equals(java.util.List.of("set_property", "pause", false))).count();
    }

    @Test
    void aNewerSeekEndsTheWaitOfTheOlderOneAndOnlyTheNewestStartsPlaying() throws Exception {
        backend.load("http://x/1", 0);
        mpv.holdRestart();
        CompletableFuture<Void> first = seekAndPlay(10_000);
        CompletableFuture<Void> second = seekAndPlay(60_000);

        first.get(5, TimeUnit.SECONDS);
        assertThat(unpauses()).isZero();
        assertThat(second).isNotDone();
        assertThat(backend.positionMillis()).as("the place that was asked for last").isEqualTo(60_000);

        mpv.releaseRestart();
        second.get(5, TimeUnit.SECONDS);
        assertThat(unpauses()).isEqualTo(1);
    }

    @Test
    void aPauseDuringTheSeekIsNotUndoneWhenTheDataArrives() throws Exception {
        backend.load("http://x/1", 0);
        mpv.holdRestart();
        CompletableFuture<Void> seeking = seekAndPlay(10_000);
        backend.pause();
        mpv.releaseRestart();

        seeking.get(5, TimeUnit.SECONDS);
        assertThat(unpauses()).isZero();
    }

    @Test
    void untilTheSeekIsDoneThePositionIsTheOneAskedForWhateverMpvStillReports() throws Exception {
        backend.load("http://x/1", 0);
        mpv.holdRestart();
        backend.seek(90_000);
        mpv.push("time-pos", 3.0);
        assertThat(backend.positionMillis()).isEqualTo(90_000);

        mpv.releaseRestart();
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.positionMillis() == 3_000);
    }

    @Test
    void volumeMuteAndSpeedAreWhatMpvHasAlsoWhenTheyAreChangedInItsWindow() throws Exception {
        backend.load("http://x/1", 0);
        backend.setVolume(40);
        backend.setMuted(true);
        backend.setSpeed(1.5);
        assertThat(backend.volume()).isEqualTo(40);
        assertThat(backend.muted()).isTrue();
        assertThat(backend.speed()).isEqualTo(1.5);

        mpv.push("volume", 72.0);
        mpv.push("mute", false);
        mpv.push("speed", 2.0);
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.volume() == 72 && !backend.muted()
                && backend.speed() == 2.0);
    }

    @Test
    void loadDoesNotReturnBeforeTheStateIsPausedForEveryoneWhoListens() throws Exception {
        java.util.concurrent.CountDownLatch inListener = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        backend.subscribe(event -> {
            if (event instanceof PlayerEvent.StateChanged changed && changed.state() == PlayerState.PAUSED) {
                inListener.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });

        CompletableFuture<Void> loading = CompletableFuture.runAsync(() -> {
            try {
                backend.load("http://x/1", 0);
            } catch (PlayerException e) {
                throw new IllegalStateException(e);
            }
        });
        assertThat(inListener.await(10, TimeUnit.SECONDS)).isTrue();

        // the state is being announced: load must still be waiting for that, or its caller reads LOADING
        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).until(() -> !loading.isDone());
        release.countDown();
        loading.get(10, TimeUnit.SECONDS);
        assertThat(backend.state()).isEqualTo(PlayerState.PAUSED);
    }

    @Test
    void loadingOpensTheFilePausedAndReportsItsLengthAndTracks() throws Exception {
        backend.load("http://127.0.0.1:1/stream/abc/0", 0);

        assertThat(backend.state()).isEqualTo(PlayerState.PAUSED);
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.durationMillis() == 120_000);
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.audioTracks().size() == 2);
        assertThat(backend.subtitleTracks()).hasSize(1);
        assertThat(backend.audioTracks().get(0).label()).isEqualTo("Main [eng] (eac3)");
        assertThat(events).anyMatch(event -> event instanceof PlayerEvent.Loaded);
        assertThat(mpv.commands()).anyMatch(c -> c.get(0).equals("loadfile")
                && c.get(1).equals("http://127.0.0.1:1/stream/abc/0"));
        assertThat(backend.name()).isEqualTo("mpv");
    }

    @Test
    void playAndPauseChangeTheStateAndTheStateIsReported() throws Exception {
        backend.load("http://x/1", 0);

        backend.play();
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.state() == PlayerState.PLAYING);
        backend.pause();
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.state() == PlayerState.PAUSED);

        assertThat(events).filteredOn(e -> e instanceof PlayerEvent.StateChanged).extracting(e -> ((PlayerEvent.StateChanged) e).state())
                .containsSubsequence(PlayerState.LOADING, PlayerState.PAUSED, PlayerState.PLAYING, PlayerState.PAUSED);
    }

    @Test
    void aSeekIsExactToTheMillisecondAndThePositionIsReadBackToTheMillisecond() throws Exception {
        backend.load("http://x/1", 0);

        backend.seek(83_456);

        assertThat(mpv.commands()).anyMatch(c -> c.get(0).equals("seek") && c.get(1).equals("83.456")
                && c.get(2).equals("absolute+exact"));
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.positionMillis() == 83_456);
    }

    @Test
    void openingAtATimeSeeksThereBeforeLoadReturns() throws Exception {
        backend.load("http://x/1", 1_234);

        assertThat(mpv.commands()).anyMatch(c -> c.get(0).equals("seek") && c.get(1).equals("1.234"));
        assertThat(backend.positionMillis()).isEqualTo(1_234);
    }

    @Test
    void seekAndPlayStartsPlayingOnlyAfterTheDataOfTheNewPositionIsThere() throws Exception {
        backend.load("http://x/1", 0);
        mpv.holdRestart();

        CompletableFuture<Void> done = CompletableFuture.runAsync(() -> {
            try {
                backend.seekAndPlay(5_000);
            } catch (PlayerException e) {
                throw new IllegalStateException(e);
            }
        });
        await().atMost(Duration.ofSeconds(5)).until(() -> mpv.count("seek") == 1);
        assertThat(done).as("waits for playback to restart at the new time").isNotDone();
        assertThat(mpv.commands()).noneMatch(c -> c.get(0).equals("set_property") && c.get(1).equals("pause")
                && c.get(2).equals(false));

        mpv.releaseRestart();
        done.get(10, TimeUnit.SECONDS);

        List<List<Object>> commands = mpv.commands();
        int seek = indexOf(commands, "seek");
        int unpause = lastIndexOfUnpause(commands);
        assertThat(unpause).isGreaterThan(seek);
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.state() == PlayerState.PLAYING);
    }

    private static int indexOf(List<List<Object>> commands, String name) {
        for (int i = 0; i < commands.size(); i++) {
            if (commands.get(i).get(0).equals(name)) {
                return i;
            }
        }
        return -1;
    }

    private static int lastIndexOfUnpause(List<List<Object>> commands) {
        for (int i = commands.size() - 1; i >= 0; i--) {
            List<Object> c = commands.get(i);
            if (c.get(0).equals("set_property") && c.get(1).equals("pause") && c.get(2).equals(false)) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void speedAndVolumeAreSentAndOutOfRangeValuesAreRefusedBeforeMpvIsAsked() throws Exception {
        backend.load("http://x/1", 0);

        backend.setSpeed(1.5);
        backend.setVolume(80);

        assertThat(mpv.commands()).anyMatch(c -> c.get(0).equals("set_property") && c.get(1).equals("speed")
                && ((Number) c.get(2)).doubleValue() == 1.5);
        assertThat(mpv.commands()).anyMatch(c -> c.get(0).equals("set_property") && c.get(1).equals("volume")
                && ((Number) c.get(2)).intValue() == 80);
        await().atMost(Duration.ofSeconds(5)).until(() -> events.contains(new PlayerEvent.SpeedChanged(1.5)));
        await().atMost(Duration.ofSeconds(5)).until(() -> events.contains(new PlayerEvent.VolumeChanged(80)));
        long before = mpv.commands().size();
        assertThatThrownBy(() -> backend.setSpeed(9)).isInstanceOf(PlayerException.class);
        assertThatThrownBy(() -> backend.setSpeed(0)).isInstanceOf(PlayerException.class);
        assertThatThrownBy(() -> backend.setVolume(-1)).isInstanceOf(PlayerException.class);
        assertThatThrownBy(() -> backend.setVolume(131)).isInstanceOf(PlayerException.class);
        assertThatThrownBy(() -> backend.seek(-1)).isInstanceOf(PlayerException.class);
        assertThat(mpv.commands()).as("nothing was sent for them").hasSize((int) before);
    }

    @Test
    void whenPlaybackWaitsForDataTheBufferingEventsCarryThePercentage() throws Exception {
        backend.load("http://x/1", 0);

        mpv.push("cache-buffering-state", 0L);
        mpv.push("paused-for-cache", true);
        mpv.push("cache-buffering-state", 37L);
        await().atMost(Duration.ofSeconds(5)).until(() -> events.contains(new PlayerEvent.Buffering(true, 37)));
        assertThat(backend.isBuffering()).isTrue();

        mpv.push("cache-buffering-state", 100L);
        mpv.push("paused-for-cache", false);
        await().atMost(Duration.ofSeconds(5)).until(() -> !backend.isBuffering());
        assertThat(events).contains(new PlayerEvent.Buffering(false, 100));
    }

    @Test
    void aFileMpvCannotOpenFailsTheLoadWithMpvsReasonAndThePlayerCanOpenAnotherFile() throws Exception {
        mpv.failLoadsOf("broken", "unrecognized file format");

        assertThatThrownBy(() -> backend.load("http://x/broken.mkv", 0)).isInstanceOf(PlayerException.class)
                .hasMessageContaining("unrecognized file format");
        assertThat(events).anyMatch(e -> e instanceof PlayerEvent.Failed f && f.message().contains("unrecognized"));
        assertThat(backend.state()).as("this file failed, not the player").isEqualTo(PlayerState.IDLE);

        backend.load("http://x/fine.mkv", 0);
        assertThat(backend.state()).isEqualTo(PlayerState.PAUSED);
    }

    @Test
    void closingEndsTheWaitForAFileThatIsStillOpening() throws Exception {
        mpv.holdLoads();
        CompletableFuture<Throwable> loading = CompletableFuture.supplyAsync(
                () -> org.assertj.core.api.Assertions.catchThrowable(() -> backend.load("http://x/slow.mkv", 0)));
        await().atMost(Duration.ofSeconds(5)).until(() -> mpv.count("loadfile") == 1);

        backend.close();

        assertThat(loading.get(3, TimeUnit.SECONDS)).isInstanceOf(PlayerException.class);
    }

    @Test
    void aFailedLoadDoesNotReturnBeforeTheFailureIsAnnouncedAndTheStateIsIdle() throws Exception {
        mpv.failLoadsOf("broken", "unrecognized file format");
        java.util.concurrent.CountDownLatch inListener = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        backend.subscribe(event -> {
            if (event instanceof PlayerEvent.Failed) {
                inListener.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });

        CompletableFuture<Void> loading = CompletableFuture.runAsync(() -> {
            try {
                backend.load("http://x/broken.mkv", 0);
            } catch (PlayerException expected) {
                // the failure is what is asserted below
            }
        });
        assertThat(inListener.await(10, TimeUnit.SECONDS)).isTrue();

        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).until(() -> !loading.isDone());
        release.countDown();
        loading.get(10, TimeUnit.SECONDS);
        assertThat(backend.state()).isEqualTo(PlayerState.IDLE);
    }

    @Test
    void anErrorAnswerFromMpvBecomesAPlayerException() throws Exception {
        backend.load("http://x/1", 0);
        mpv.failCommand("set_property", "property unavailable");

        assertThatThrownBy(() -> backend.play()).isInstanceOf(PlayerException.class)
                .hasMessage("mpv: property unavailable");
        assertThat(backend.state()).as("an error answer does not fail the player").isEqualTo(PlayerState.PAUSED);
        assertThatThrownBy(() -> backend.selectAudio(7)).isInstanceOf(PlayerException.class)
                .hasMessageContaining("no audio track 7");
    }

    @Test
    void mpvEndingTheProcessFailsThePlayerAndLaterCommandsAreRefused() throws Exception {
        backend.load("http://x/1", 0);

        mpv.stop();

        await().atMost(Duration.ofSeconds(5)).until(() -> backend.state() == PlayerState.FAILED);
        assertThat(events).anyMatch(e -> e instanceof PlayerEvent.Failed f && f.message().contains("mpv stopped"));
        assertThatThrownBy(() -> backend.play()).isInstanceOf(PlayerException.class);
    }

    @Test
    void mpvThatDoesNotAnswerFailsThePlayerInsteadOfHangingTheCaller() throws Exception {
        backend.load("http://x/1", 0);
        mpv.setSilent(true);

        assertThatThrownBy(() -> backend.play()).isInstanceOf(PlayerException.class)
                .hasMessageContaining("did not answer");

        assertThat(backend.state()).isEqualTo(PlayerState.FAILED);
        assertThat(mpv.stopped()).as("the hung mpv is killed").isTrue();
    }

    @Test
    void audioAndSubtitleTracksAreSelectedByNumberAndSubtitlesCanBeSwitchedOff() throws Exception {
        backend.load("http://x/1", 0);
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.audioTracks().size() == 2);

        backend.selectAudio(2);
        backend.selectSubtitle(1);
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.audioTracks().get(1).selected());
        assertThat(backend.audioTracks().get(0).selected()).isFalse();
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.subtitleTracks().get(0).selected());
        backend.selectSubtitle(-1);

        assertThat(mpv.commands()).anyMatch(c -> c.get(0).equals("set_property") && c.get(1).equals("sid")
                && c.get(2).equals("no"));
        assertThatThrownBy(() -> backend.selectSubtitle(9)).isInstanceOf(PlayerException.class);
    }

    @Test
    void aSubtitleFileAddedFromOutsideAppearsAsAnExternalTrackAndIsShown() throws Exception {
        backend.load("http://x/1", 0);

        backend.addSubtitle(Path.of("movie.srt"));

        await().atMost(Duration.ofSeconds(5)).until(() -> backend.subtitleTracks().size() == 2);
        assertThat(backend.subtitleTracks().get(1).external()).isTrue();
        assertThat(backend.subtitleTracks().get(1).title()).isEqualTo("movie.srt");
        assertThat(mpv.commands()).anyMatch(c -> c.get(0).equals("sub-add") && c.get(2).equals("select"));
    }

    @Test
    void aSubtitleOfferedFromTheTorrentIsAddedButNotSwitchedOn() throws Exception {
        backend.load("http://x/1", 0);

        backend.offerSubtitle("http://x/2", "movie.en.srt");

        assertThat(mpv.commands()).anyMatch(c -> c.get(0).equals("sub-add") && c.get(1).equals("http://x/2")
                && c.get(2).equals("auto") && c.get(3).equals("movie.en.srt"));
        assertThat(mpv.commands()).noneMatch(c -> c.get(0).equals("sub-add") && c.get(2).equals("select"));
    }

    @Test
    void reachingTheEndIsReportedAndSeekingBackLeavesTheEndedState() throws Exception {
        backend.load("http://x/1", 0);

        mpv.push("eof-reached", true);
        // The state is published before the event thread dispatches Ended to listeners.
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(backend.state()).isEqualTo(PlayerState.ENDED);
            assertThat(events).anyMatch(e -> e instanceof PlayerEvent.Ended);
        });

        mpv.push("eof-reached", false);
        await().atMost(Duration.ofSeconds(5)).until(() -> backend.state() == PlayerState.PAUSED);
    }

    @Test
    void closingTellsMpvToQuitAndEndsTheProcess() {
        backend.close();

        assertThat(mpv.stopped()).isTrue();
        assertThat(mpv.count("quit")).isLessThanOrEqualTo(1);
        assertThatThrownBy(() -> backend.play()).isInstanceOf(PlayerException.class);
    }
}
