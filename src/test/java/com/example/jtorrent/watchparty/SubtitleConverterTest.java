package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** SubRip files become WebVTT, which is what a browser can show over a video. */
class SubtitleConverterTest {

    @Test
    void srtTimesGetDotsAndTheFileGetsTheHeader() {
        String srt = "1\r\n00:00:01,500 --> 00:00:03,000\r\nHello\r\n\r\n2\r\n01:02:03,004 --> 01:02:05,999\r\nWorld <i>again</i>\r\nsecond line\r\n";

        String vtt = SubtitleConverter.toVtt(srt.getBytes(StandardCharsets.UTF_8));

        assertThat(vtt).startsWith("WEBVTT\n\n");
        assertThat(vtt).contains("00:00:01.500 --> 00:00:03.000\nHello\n");
        assertThat(vtt).contains("01:02:03.004 --> 01:02:05.999\nWorld <i>again</i>\nsecond line\n");
        assertThat(vtt).doesNotContain("\r").doesNotContain(",500");
    }

    @Test
    void aByteOrderMarkAndOldEncodingsAreHandled() {
        byte[] bom = "﻿1\n00:00:01,000 --> 00:00:02,000\nCafé\n".getBytes(StandardCharsets.UTF_8);
        byte[] latin1 = "1\n00:00:01,000 --> 00:00:02,000\nCafé\n".getBytes(StandardCharsets.ISO_8859_1);

        assertThat(SubtitleConverter.toVtt(bom)).startsWith("WEBVTT").contains("Café");
        assertThat(SubtitleConverter.toVtt(latin1)).contains("Café");
    }

    @Test
    void aVttFileIsKeptAsItIsAndNonsenseGivesAnEmptyButValidFile() {
        String vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi\n";

        assertThat(SubtitleConverter.toVtt(vtt.getBytes(StandardCharsets.UTF_8))).isEqualTo(vtt);
        assertThat(SubtitleConverter.toVtt("not subtitles at all".getBytes(StandardCharsets.UTF_8))).isEqualTo("WEBVTT\n\n");
    }

    @Test
    void thePartsOfACueThatCouldBreakOutOfTheVideoAreMadeHarmless() {
        String srt = "1\n00:00:01,000 --> 00:00:02,000\n<script>alert(1)</script>\n--> not a time\n";

        String vtt = SubtitleConverter.toVtt(srt.getBytes(StandardCharsets.UTF_8));

        assertThat(vtt).doesNotContain("<script>").contains("&lt;script&gt;");
        assertThat(vtt).doesNotContain("\n--> not a time");
    }
}
