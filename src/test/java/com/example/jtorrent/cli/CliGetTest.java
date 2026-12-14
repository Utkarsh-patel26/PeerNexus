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

/** {@code peernexus get <link>}: refuses what is not a share link, and says why, before touching the network. */
@Timeout(60)
class CliGetTest {

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final Cli cli = new Cli(new PrintStream(outBytes, true, StandardCharsets.UTF_8),
            new PrintStream(errBytes, true, StandardCharsets.UTF_8), args -> { }, args -> { });

    private Path config() throws Exception {
        Path file = tempDir.resolve("config.json");
        Files.writeString(file, "{\"stateDirectory\": \"" + tempDir.resolve("state").toString().replace("\\", "\\\\")
                + "\", \"dhtEnabled\": false}");
        return file;
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void aLinkIsRequired() {
        assertThat(cli.check(new String[] {"get"})).hasValueSatisfying(
                problem -> assertThat(problem).contains("get <link>"));
    }

    @Test
    void aLinkAndAnOptionalFolderAreAccepted() {
        assertThat(cli.check(new String[] {"get", "peernexus://s/x", "out"})).isEmpty();
        assertThat(cli.check(new String[] {"get", "peernexus://s/x", "out", "extra"})).isPresent();
    }

    @Test
    void somethingThatIsNotAShareLinkIsRefusedWithTheReason() throws Exception {
        int code = cli.run(new String[] {"get", "http://example.com/file.zip", "--config", config().toString()});

        assertThat(code).isNotZero();
        assertThat(err()).contains("not a share link");
    }

    @Test
    void aLinkWithABadHashIsRefusedWithTheReason() throws Exception {
        int code = cli.run(new String[] {"get", "peernexus://s/short?n=x", "--config", config().toString()});

        assertThat(code).isNotZero();
        assertThat(err()).contains("info hash");
    }

    @Test
    void theHelpTextListsTheCommand() {
        assertThat(cli.usage()).contains("get <link>");
    }
}
