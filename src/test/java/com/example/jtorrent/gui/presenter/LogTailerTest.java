package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.gui.presenter.LogTailer.Line;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The log viewer's source: new lines of the log file, rotation and truncation included, with level and text filters. */
class LogTailerTest {

    @TempDir
    Path tempDir;

    private static final String INFO = "2026-12-11 10:00:00.000 [INFO ] [core] started";
    private static final String WARN = "2026-12-11 10:00:01.000 [WARN ] [peer] slow peer";
    private static final String ERROR = "2026-12-11 10:00:02.000 [ERROR] [disk] write failed";

    private Path log() {
        return tempDir.resolve("app.log");
    }

    private void append(String... lines) throws IOException {
        Files.writeString(log(), String.join("\n", lines) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    @Test
    void aMissingFileGivesNoLinesAndThenTheLinesOnceItExists() throws IOException {
        LogTailer tailer = new LogTailer(log(), 100);

        assertThat(tailer.poll()).isEmpty();
        append(INFO, WARN);

        assertThat(tailer.poll()).extracting(Line::text).containsExactly(INFO, WARN);
    }

    @Test
    void eachPollReturnsOnlyWhatWasWrittenSinceTheLast() throws IOException {
        LogTailer tailer = new LogTailer(log(), 100);
        append(INFO);
        assertThat(tailer.poll()).hasSize(1);

        assertThat(tailer.poll()).isEmpty();
        append(WARN, ERROR);

        assertThat(tailer.poll()).extracting(Line::level).containsExactly("WARN", "ERROR");
    }

    @Test
    void aLineWrittenInPiecesIsReturnedOnlyWhenComplete() throws IOException {
        LogTailer tailer = new LogTailer(log(), 100);
        Files.writeString(log(), "2026-12-11 10:00:00.000 [INFO ] [core] half a li", StandardOpenOption.CREATE);

        assertThat(tailer.poll()).isEmpty();
        Files.writeString(log(), "ne\n", StandardOpenOption.APPEND);

        assertThat(tailer.poll()).extracting(Line::text).containsExactly("2026-12-11 10:00:00.000 [INFO ] [core] half a line");
    }

    @Test
    void aTruncatedOrRotatedFileIsReadFromItsStartAgain() throws IOException {
        LogTailer tailer = new LogTailer(log(), 100);
        append(INFO, WARN, ERROR);
        assertThat(tailer.poll()).hasSize(3);

        Files.writeString(log(), "2026-12-11 11:00:00.000 [INFO ] [core] after rotation\n");

        assertThat(tailer.poll()).extracting(Line::text).containsExactly("2026-12-11 11:00:00.000 [INFO ] [core] after rotation");
    }

    @Test
    void continuationLinesOfAStackTraceTakeTheLevelOfTheirEntry() throws IOException {
        LogTailer tailer = new LogTailer(log(), 100);
        append(ERROR, "java.io.IOException: disk full", "\tat com.example.Disk.write(Disk.java:10)", INFO);

        List<Line> lines = tailer.poll();

        assertThat(lines).extracting(Line::level).containsExactly("ERROR", "ERROR", "ERROR", "INFO");
    }

    @Test
    void onlyTheLastLinesAreKeptWhenTheFileIsBiggerThanTheBuffer() throws IOException {
        LogTailer tailer = new LogTailer(log(), 3);
        for (int i = 0; i < 10; i++) {
            append("2026-12-11 10:00:0" + i + ".000 [INFO ] [core] line " + i);
        }

        assertThat(tailer.poll()).extracting(Line::text).hasSize(3).last().asString().endsWith("line 9");
    }

    @Test
    void filteringByLevelAndText() {
        List<Line> lines = List.of(new Line("INFO", INFO), new Line("WARN", WARN), new Line("ERROR", ERROR));

        assertThat(LogTailer.filter(lines, "WARN", "")).extracting(Line::level).containsExactly("WARN", "ERROR");
        assertThat(LogTailer.filter(lines, "TRACE", "disk")).extracting(Line::level).containsExactly("ERROR");
        assertThat(LogTailer.filter(lines, "ERROR", "peer")).isEmpty();
        assertThat(LogTailer.filter(lines, "TRACE", "  ")).hasSize(3);
    }
}
