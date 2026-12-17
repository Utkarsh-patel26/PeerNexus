package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Which H.264 encoders are tried on which system, and in what order. */
class FfmpegEncodersTest {

    private static List<String> names(String os) {
        return FfmpegEncoders.forSystem(os).stream().map(arguments -> arguments.get(arguments.indexOf("-c:v") + 1)).toList();
    }

    @Test
    void windowsTriesTheThreeHardwareEncodersThenOpenH264ThenX264() {
        assertThat(names("Windows 11")).containsExactly("h264_nvenc", "h264_qsv", "h264_amf", "libopenh264", "libx264");
    }

    @Test
    void macTriesVideoToolboxFirst() {
        assertThat(names("Mac OS X")).containsExactly("h264_videotoolbox", "libopenh264", "libx264");
    }

    @Test
    void linuxTriesNvencAndQuickSyncAndKeepsAmfAndVideoToolboxOut() {
        assertThat(names("Linux")).containsExactly("h264_nvenc", "h264_qsv", "libopenh264", "libx264");
    }

    @Test
    void anUnknownSystemStillGetsASoftwareEncoder() {
        assertThat(names(null)).endsWith("libopenh264", "libx264");
        assertThat(names("")).isNotEmpty();
    }

    @Test
    void everyEncoderAsksForAnAverageRateExceptX264() {
        for (List<String> encoder : FfmpegEncoders.forSystem("Windows 11")) {
            boolean x264 = encoder.contains("libx264");
            assertThat(encoder.contains("-b:v")).isEqualTo(!x264);
        }
    }
}
