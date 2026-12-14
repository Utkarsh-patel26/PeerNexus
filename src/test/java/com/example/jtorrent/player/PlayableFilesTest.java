package com.example.jtorrent.player;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PlayableFilesTest {

    @Test
    void theCommonVideoAndAudioFormatsArePlayableWhateverTheCase() {
        for (String name : new String[] {"a.mkv", "a.MP4", "dir/a.webm", "a.avi", "a.mov", "b.m4v", "a.ts", "a.hevc",
            "a.mp3", "a.FLAC", "a.ogg", "a.opus", "a.m4a", "a.wav", "a.mka", "C:\\x\\a.wmv"}) {
            assertThat(PlayableFiles.isPlayable(name)).as(name).isTrue();
        }
    }

    @Test
    void otherFilesAreNotPlayable() {
        for (String name : new String[] {"a.txt", "a.srt", "a.nfo", "a.jpg", "a.zip", "a", "a.", ".mkv.part", "x.iso"}) {
            assertThat(PlayableFiles.isPlayable(name)).as(name).isFalse();
        }
    }

    @Test
    void audioFilesAreToldFromVideoAndSubtitlesFromBoth() {
        assertThat(PlayableFiles.isAudio("a.flac")).isTrue();
        assertThat(PlayableFiles.isAudio("a.mkv")).isFalse();
        assertThat(PlayableFiles.isSubtitle("a.srt")).isTrue();
        assertThat(PlayableFiles.isSubtitle("a.ASS")).isTrue();
        assertThat(PlayableFiles.isSubtitle("a.mkv")).isFalse();
    }

    @Test
    void theExtensionIsTheTextAfterTheLastDotOfTheFileNameOnly() {
        assertThat(PlayableFiles.extension("some.dir/file")).isEmpty();
        assertThat(PlayableFiles.extension("a.b.MKV")).isEqualTo("mkv");
    }
}
