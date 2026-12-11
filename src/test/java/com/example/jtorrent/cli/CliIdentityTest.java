package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code peernexus id}: prints the NodeId, and replaces a damaged identity only with --reset-identity. */
@Timeout(60)
class CliIdentityTest {

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final Cli cli = new Cli(new PrintStream(outBytes, true, StandardCharsets.UTF_8),
            new PrintStream(errBytes, true, StandardCharsets.UTF_8), args -> { }, args -> { });

    private Path config() throws Exception {
        Path file = tempDir.resolve("config.json");
        Files.writeString(file, "{\"stateDirectory\": \"" + tempDir.resolve("state").toString().replace("\\", "\\\\")
                + "\"}");
        return file;
    }

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void printsTheSameNodeIdEveryTime() throws Exception {
        assertThat(cli.run(new String[] {"id", "--config", config().toString()})).as(err()).isZero();
        String first = out().trim();
        assertThat(first).matches("[a-z2-7]{52}");

        outBytes.reset();
        assertThat(cli.run(new String[] {"id", "--config", config().toString()})).isZero();
        assertThat(out().trim()).isEqualTo(first);
    }

    @Test
    void aDamagedIdentityFailsWithAClearMessageUnlessResetIsAsked() throws Exception {
        Path config = config();
        assertThat(cli.run(new String[] {"id", "--config", config.toString()})).isZero();
        String old = out().trim();
        Files.writeString(tempDir.resolve("state").resolve("identity.json"), "broken");

        assertThat(cli.run(new String[] {"id", "--config", config.toString()})).isEqualTo(1);
        assertThat(err()).contains("damaged").contains("--reset-identity");
        assertThat(Files.readString(tempDir.resolve("state").resolve("identity.json"))).isEqualTo("broken");

        outBytes.reset();
        assertThat(cli.run(new String[] {"id", "--reset-identity", "--config", config.toString()})).isZero();
        assertThat(out().trim()).matches("[a-z2-7]{52}").isNotEqualTo(old);
    }

    @Test
    void resetIdentityIsOnlyForTheIdCommand() {
        assertThat(cli.run(new String[] {"validate-torrent", "x.torrent", "--reset-identity"})).isEqualTo(2);
    }

    @Test
    void helpListsTheCommand() {
        cli.run(new String[] {"--help"});
        assertThat(out()).contains("id [--reset-identity]");
    }
}
