package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Finding FFmpeg: the variable, then next to the program, then the PATH; nothing when none is there. */
class FfmpegLocatorTest {

    @TempDir
    Path tempDir;

    private Path program(Path dir, String name) throws Exception {
        Files.createDirectories(dir);
        Path file = Files.writeString(dir.resolve(name), "x");
        assertThat(file.toFile().setExecutable(true)).isTrue();
        return file;
    }

    @Test
    void theVariableWinsWhenItNamesAFile() throws Exception {
        Path chosen = program(tempDir.resolve("mine"), "my-ffmpeg");
        Path onPath = program(tempDir.resolve("bin"), FfmpegLocator.programName());

        List<String> found = FfmpegLocator.find(Map.of("PEERNEXUS_FFMPEG", chosen.toString(), "PATH", onPath.getParent().toString()),
                tempDir.resolve("app"));

        assertThat(found).containsExactly(chosen.toString());
    }

    @Test
    void aVariableThatNamesNothingIsNotTrustedAndTheSearchGoesOn() throws Exception {
        Path onPath = program(tempDir.resolve("bin"), FfmpegLocator.programName());

        List<String> found = FfmpegLocator.find(Map.of("PEERNEXUS_FFMPEG", tempDir.resolve("gone").toString(),
                "PATH", onPath.getParent().toString()), tempDir.resolve("app"));

        assertThat(found).containsExactly(onPath.toString());
    }

    @Test
    void theOneNextToTheProgramComesBeforeThePath() throws Exception {
        Path beside = program(tempDir.resolve("app"), FfmpegLocator.programName());
        Path onPath = program(tempDir.resolve("bin"), FfmpegLocator.programName());

        List<String> found = FfmpegLocator.find(Map.of("PATH", onPath.getParent().toString()), tempDir.resolve("app"));

        assertThat(found).containsExactly(beside.toString());
    }

    @Test
    void nothingFoundGivesNull() {
        assertThat(FfmpegLocator.find(Map.of("PATH", tempDir.resolve("empty").toString()), tempDir.resolve("app"))).isNull();
        assertThat(FfmpegLocator.find(Map.of(), null)).isNull();
    }
}
