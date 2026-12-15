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
            PlayerFactory.Decision decision = PlayerFactory.decide(MPV, name);
            assertThat(decision.kind()).as(name).isEqualTo(PlayerFactory.Kind.MPV);
            assertThat(decision.message()).as(name).isEmpty();
        }
    }

    @Test
    void withoutMpvNothingPlaysAndTheMessageSaysWhatToInstallAndWhichFileItWasAbout() {
        for (String name : new String[] {"a.mkv", "a.mp4", "a.webm", "a.mp3", "a.flac"}) {
            PlayerFactory.Decision decision = PlayerFactory.decide(Optional.empty(), name);
            assertThat(decision.kind()).as(name).isEqualTo(PlayerFactory.Kind.UNAVAILABLE);
            assertThat(decision.message()).contains("mpv was not found").contains("apt install mpv")
                    .contains("PEERNEXUS_MPV").contains(name.substring(name.indexOf('.') + 1).toUpperCase());
        }
    }

    @Test
    void aFileWithNoExtensionIsStillAnsweredWithTheInstallMessage() {
        PlayerFactory.Decision decision = PlayerFactory.decide(Optional.empty(), "movie");

        assertThat(decision.kind()).isEqualTo(PlayerFactory.Kind.UNAVAILABLE);
        assertThat(decision.message()).startsWith("This file").contains("PEERNEXUS_MPV");
    }
}
