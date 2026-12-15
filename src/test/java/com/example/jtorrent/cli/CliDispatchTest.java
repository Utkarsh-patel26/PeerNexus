package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.util.BuildInfo;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** What the command line starts: the server, a command, usage or an error. */
@Timeout(30)
class CliDispatchTest {

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final List<List<String>> serverLaunches = new ArrayList<>();
    private final Cli cli = new Cli(new PrintStream(outBytes, true, StandardCharsets.UTF_8),
            new PrintStream(errBytes, true, StandardCharsets.UTF_8), serverLaunches::add);

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void noArgumentsStartTheServer() {
        int code = cli.run(new String[0]);

        assertThat(code).isZero();
        assertThat(serverLaunches).containsExactly(List.of());
    }

    @Test
    void theLaunchOptionsAloneStartTheServerWithThem() {
        assertThat(cli.run(new String[] {"--config", "my.json", "-o", "/data", "--max-upload", "500",
                "--max-download", "2000", "--stream-port", "9000"})).isZero();

        assertThat(serverLaunches).containsExactly(
                List.of("--config", "my.json", "-o", "/data", "--max-upload", "500", "--max-download", "2000",
                        "--stream-port", "9000"));
    }

    @Test
    void thereIsNoDesktopApplicationToStartAnyMore() {
        assertThat(cli.run(new String[] {"gui"})).isEqualTo(2);
        assertThat(cli.run(new String[] {"--gui"})).isEqualTo(2);

        assertThat(serverLaunches).isEmpty();
        assertThat(err()).contains("Unknown command: gui");
    }

    @Test
    void serveAndHeadlessStartTheServerWithTheRemainingArguments() {
        assertThat(cli.run(new String[] {"serve"})).isZero();
        assertThat(cli.run(new String[] {"headless", "--port", "9090", "--ws-port", "9091"})).isZero();
        assertThat(cli.run(new String[] {"serve", "--ui-dir", "ui/dist", "--bind", "127.0.0.1", "--open"})).isZero();

        assertThat(serverLaunches).containsExactly(List.of(), List.of("--port", "9090", "--ws-port", "9091"),
                List.of("--ui-dir", "ui/dist", "--bind", "127.0.0.1", "--open"));
    }

    @Test
    void helpPrintsUsageListingEveryCommandAndExitsZero() {
        for (String form : new String[] {"--help", "-h", "help"}) {
            outBytes.reset();
            assertThat(cli.run(new String[] {form})).as(form).isZero();
            assertThat(out()).contains("Usage:", "download", "magnet", "create", "validate-torrent", "serve", "debug",
                    "--config", "--max-upload", "--stream-port");
        }
        assertThat(serverLaunches).isEmpty();
        assertThat(err()).isEmpty();
    }

    @Test
    void anUnknownCommandPrintsUsageToStderrAndExitsNonZero() {
        int code = cli.run(new String[] {"frobnicate"});

        assertThat(code).isNotZero();
        assertThat(err()).contains("Unknown command: frobnicate").contains("Usage:");
        assertThat(out()).isEmpty();
        assertThat(serverLaunches).isEmpty();
    }

    @Test
    void versionPrintsTheBuildVersion() {
        assertThat(cli.run(new String[] {"--version"})).isZero();

        assertThat(BuildInfo.version()).isNotEqualTo("unknown").isNotBlank();
        assertThat(out()).contains(BuildInfo.version());
    }

    @Test
    void theOldDiagnosticCommandsAreGone() {
        for (String old : new String[] {"peer-test", "storage-test", "run-scheduler-test", "announce-test"}) {
            errBytes.reset();
            assertThat(cli.run(new String[] {old})).as(old).isNotZero();
            assertThat(err()).contains("Unknown command: " + old);
        }
    }

    @Test
    void missingArgumentsAndBadValuesAreRefusedWithAMessage() {
        assertThat(cli.check(new String[] {"download"})).hasValueSatisfying(m -> assertThat(m).contains("download"));
        assertThat(cli.check(new String[] {"download", "a.torrent", "--max-upload", "fast"}))
                .hasValueSatisfying(m -> assertThat(m).contains("--max-upload"));
        assertThat(cli.check(new String[] {"create", "dir"})).hasValueSatisfying(m -> assertThat(m).contains("create"));
        assertThat(cli.check(new String[] {"create", "d", "o.torrent", "--piece-size", "100"}))
                .hasValueSatisfying(m -> assertThat(m).contains("--piece-size"));
        assertThat(cli.check(new String[] {"download", "a.torrent", "--bogus"}))
                .hasValueSatisfying(m -> assertThat(m).contains("Unknown option: --bogus"));
        assertThat(cli.check(new String[] {"debug"})).hasValueSatisfying(m -> assertThat(m).contains("debug"));
        assertThat(cli.check(new String[] {"download", "a.torrent"})).isEmpty();
    }

    @Test
    void aCommandWithBadArgumentsExitsWithUsageErrorAndRunsNothing() {
        int code = cli.run(new String[] {"download"});

        assertThat(code).isEqualTo(2);
        assertThat(err()).contains("download");
        assertThat(out()).isEmpty();
    }
}
