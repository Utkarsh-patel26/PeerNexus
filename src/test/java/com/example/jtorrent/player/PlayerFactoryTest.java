package com.example.jtorrent.player;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PlayerFactoryTest {

    private static final Optional<Path> MPV = Optional.of(Path.of("/usr/bin/mpv"));

    @Test
    void withMpvEveryFormatGoesToMpv() {
        for (String name : new String[] {"a.mkv", "a.mp4", "a.webm", "a.avi", "a.hevc", "a.flac", "a.mp3"}) {
            assertThat(PlayerFactory.decide(MPV, true, name).kind()).as(name).isEqualTo(PlayerFactory.Kind.MPV);
            assertThat(PlayerFactory.decide(MPV, false, name).kind()).as(name + " without a window").isEqualTo(
                    PlayerFactory.Kind.MPV);
        }
        assertThat(PlayerFactory.decide(MPV, true, "a.mkv").message()).isEmpty();
    }

    @Test
    void withoutMpvTheBuiltInPlayerTakesTheFormatsItCanPlayAndSaysWhyItIsUsed() {
        for (String name : new String[] {"a.mp4", "a.M4V", "a.mp3", "a.wav", "a.m4a", "a.aac", "a.aiff"}) {
            PlayerFactory.Decision decision = PlayerFactory.decide(Optional.empty(), true, name);
            assertThat(decision.kind()).as(name).isEqualTo(PlayerFactory.Kind.FALLBACK);
            assertThat(decision.message()).contains("mpv was not found").contains("built-in player");
        }
    }

    @Test
    void withoutMpvAFormatTheBuiltInPlayerCannotPlayGetsAMessageThatSaysWhatToInstall() {
        for (String name : new String[] {"a.mkv", "a.webm", "a.avi", "a.hevc", "a.flac", "a.ogg"}) {
            PlayerFactory.Decision decision = PlayerFactory.decide(Optional.empty(), true, name);
            assertThat(decision.kind()).as(name).isEqualTo(PlayerFactory.Kind.UNAVAILABLE);
            assertThat(decision.message()).contains("cannot be played without mpv").contains("apt install mpv")
                    .contains("PEERNEXUS_MPV").contains(name.substring(name.indexOf('.') + 1).toUpperCase());
        }
    }

    @Test
    void withoutMpvAndWithoutAWindowEvenAnMp4HasNoPlayer() {
        PlayerFactory.Decision decision = PlayerFactory.decide(Optional.empty(), false, "a.mp4");

        assertThat(decision.kind()).isEqualTo(PlayerFactory.Kind.UNAVAILABLE);
        assertThat(decision.message()).contains("window application");
    }

    @Test
    void theBuiltInPlayerSaysWhichFormatsItTakes() {
        assertThat(JavaFxMediaBackend.supports("x.MP4")).isTrue();
        assertThat(JavaFxMediaBackend.supports("x.mkv")).isFalse();
        assertThat(JavaFxMediaBackend.supports("noextension")).isFalse();
    }
}
