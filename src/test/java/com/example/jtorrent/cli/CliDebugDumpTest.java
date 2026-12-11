package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code debug dump}: a diagnostic dump of the configured installation, without the web password. */
class CliDebugDumpTest {

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final Cli cli = new Cli(new PrintStream(outBytes, true, StandardCharsets.UTF_8),
            new PrintStream(errBytes, true, StandardCharsets.UTF_8), args -> { }, args -> { });

    @Test
    void theCommandWritesADumpOfTheConfigWithoutThePasswordAndPrintsItsPath() throws Exception {
        Path config = tempDir.resolve("c.json");
        Files.writeString(config, "{\"port\": 41234, \"webPassword\": \"hunter2-secret\"}");
        Path dumps = tempDir.resolve("dumps");

        int exit = cli.run(new String[] {"debug", "dump", "--config", config.toString(), "--output", dumps.toString()});

        assertThat(exit).as(errBytes.toString(StandardCharsets.UTF_8)).isZero();
        List<Path> files;
        try (Stream<Path> listing = Files.list(dumps)) {
            files = listing.toList();
        }
        assertThat(files).hasSize(1);
        assertThat(outBytes.toString(StandardCharsets.UTF_8)).contains(files.get(0).toString());
        String text = Files.readString(files.get(0));
        assertThat(text).contains("JTorrent Diagnostic Dump").contains("\"port\": 41234").contains("webPassword: ***")
                .doesNotContain("hunter2-secret");
    }

    @Test
    void anUnknownDebugDiagnosticIsRejectedAndTheHelpListsDump() {
        assertThat(cli.check(new String[] {"debug", "dump"})).isEmpty();
        assertThat(cli.check(new String[] {"debug", "nothing"})).isPresent();
        cli.run(new String[] {"help"});
        assertThat(outBytes.toString(StandardCharsets.UTF_8)).contains("debug dump");
    }
}
