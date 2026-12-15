package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CliBenchTest {

    private int run(ByteArrayOutputStream err, String... args) {
        PrintStream out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        return new Cli(out, new PrintStream(err, true, StandardCharsets.UTF_8), launched -> { }, launched -> { })
                .run(args);
    }

    @Test
    void benchNeedsATorrentOrMagnetAndSaysHowToCallIt() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int code = run(err, "bench");

        assertThat(code).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("bench <torrent|magnet>");
    }

    @Test
    void aTorrentFileThatIsNotThereIsReportedAndNothingIsStarted() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int code = run(err, "bench", "no-such-file.torrent", "--seconds", "10");

        assertThat(code).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("Torrent file not found");
    }

    @Test
    void aWindowShorterThanFiveSecondsIsRefused() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int code = run(err, "bench", "x.torrent", "--seconds", "2");

        assertThat(code).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("--seconds is at least 5");
    }
}
