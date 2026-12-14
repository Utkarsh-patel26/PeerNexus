package com.example.jtorrent.player;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SubtitleFinderTest {

    @Test
    void subtitlesNextToTheVideoAndInASubsFolderAreOfferedWithTheOnesNamedLikeTheVideoFirst() {
        List<String> files = List.of("Movie/Movie.2020.mkv", "Movie/Subs/English.srt", "Movie/Movie.2020.fr.srt",
            "Movie/Movie.2020.en.srt", "Movie/readme.txt", "Movie/Extras/Making of.mkv", "Movie/Extras/Making of.srt");

        List<SubtitleFinder.Offer> offers = SubtitleFinder.find(files, 0);

        assertThat(offers).extracting(SubtitleFinder.Offer::path).containsExactly("Movie/Movie.2020.en.srt",
            "Movie/Movie.2020.fr.srt", "Movie/Subs/English.srt");
        assertThat(offers).extracting(SubtitleFinder.Offer::language).containsExactly("eng", "fra", "eng");
        assertThat(offers.get(0).fileIndex()).isEqualTo(3);
        assertThat(offers.get(0).title()).isEqualTo("Movie.2020.en.srt");
    }

    @Test
    void anEpisodeGetsOnlyItsOwnSubtitlesWhenTheTorrentHoldsSeveralVideos() {
        List<String> files = List.of("S1/E1.mkv", "S1/E1.srt", "S1/E2.mkv", "S1/E2.srt", "S2/E1.mkv", "S2/E1.srt");

        assertThat(SubtitleFinder.find(files, 2)).extracting(SubtitleFinder.Offer::path).containsExactly("S1/E2.srt");
    }

    @Test
    void aSingleVideoTakesEverySubtitleFileOfTheTorrentWhereverItIs() {
        List<String> files = List.of("Movie.mkv", "Subtitles/2_Spanish.srt", "Subtitles/3_German.ass", "other/x.vtt");

        List<SubtitleFinder.Offer> offers = SubtitleFinder.find(files, 0);

        assertThat(offers).hasSize(3);
        assertThat(offers).extracting(SubtitleFinder.Offer::language).contains("spa", "deu", "");
    }

    @Test
    void aSubFileThatBelongsToAnIdxIsNotOfferedOnItsOwn() {
        List<String> files = List.of("v.mkv", "v.idx", "v.sub", "v.srt");

        assertThat(SubtitleFinder.find(files, 0)).extracting(SubtitleFinder.Offer::path).containsExactly("v.idx",
            "v.srt");
    }

    @Test
    void windowsStylePathsAreUnderstoodAndNoSubtitlesGivesAnEmptyList() {
        assertThat(SubtitleFinder.find(List.of("a\\b.mkv", "a\\b.en.srt"), 0)).hasSize(1);
        assertThat(SubtitleFinder.find(List.of("a.mkv", "a.nfo"), 0)).isEmpty();
    }
}
