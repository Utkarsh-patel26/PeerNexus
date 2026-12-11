package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every {@code java -jar target/jtorrent-gui.jar ...} command in the README goes through the same parser and dispatcher as
 * the real program. The long-running modes are replaced by recording launchers and the commands that need the network
 * are only checked, not run (they are run against fakes in {@link CliCommandsTest}).
 */
class ReadmeCliExamplesTest {

    private static final Path README = Paths.get("README.md");

    /** The shell commands in the README's code fences, continuation lines joined, tokenised like a shell would. */
    static Stream<List<String>> examples() throws IOException {
        List<List<String>> commands = new ArrayList<>();
        StringBuilder current = null;
        boolean fenced = false;
        for (String line : Files.readAllLines(README, StandardCharsets.UTF_8)) {
            if (line.startsWith("```")) {
                fenced = !fenced;
                current = null;
                continue;
            }
            if (!fenced) {
                continue;
            }
            String trimmed = line.trim();
            if (current != null) {
                current.append(' ').append(trimmed);
            } else if (trimmed.startsWith("java ")) {
                current = new StringBuilder(trimmed);
            }
            if (current != null) {
                if (current.toString().endsWith("\\")) {
                    current.setLength(current.length() - 1);
                } else {
                    commands.add(tokenise(current.toString()));
                    current = null;
                }
            }
        }
        return commands.stream().filter(tokens -> tokens.contains("-jar")).map(tokens -> {
            int jar = tokens.indexOf("-jar");
            return new ArrayList<>(tokens.subList(jar + 2, tokens.size())); // after "-jar <file>"
        });
    }

    static List<String> tokenise(String command) {
        List<String> tokens = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        boolean quoted = false;
        boolean started = false;
        for (char c : command.toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
                started = true;
            } else if (Character.isWhitespace(c) && !quoted) {
                if (started) {
                    tokens.add(token.toString());
                    token.setLength(0);
                    started = false;
                }
            } else {
                token.append(c);
                started = true;
            }
        }
        if (started) {
            tokens.add(token.toString());
        }
        return tokens;
    }

    @Test
    void theReadmeHasTheExamplesThisTestDependsOn() throws IOException {
        List<List<String>> all = examples().toList();

        assertThat(all.size()).as("number of README commands found").isGreaterThanOrEqualTo(12);
        assertThat(all).anySatisfy(args -> assertThat(args).startsWith("download"));
        assertThat(all).anySatisfy(args -> assertThat(args).startsWith("magnet"));
        assertThat(all).anySatisfy(args -> assertThat(args).startsWith("create"));
        assertThat(all).anySatisfy(args -> assertThat(args).startsWith("validate-torrent"));
        assertThat(all).anySatisfy(args -> assertThat(args).contains("--max-upload"));
        assertThat(all).anySatisfy(args -> assertThat(args).contains("--stream-port"));
        assertThat(all).anySatisfy(args -> assertThat(args).contains("--config"));
    }

    @Test
    void theUsageTextInTheReadmeIsTheTextTheProgramPrints() throws IOException {
        String readme = Files.readString(README, StandardCharsets.UTF_8).replace("\r\n", "\n");

        assertThat(readme).contains(Cli.usage());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("examples")
    void everyReadmeCommandIsAcceptedAndDispatchedByTheProgram(List<String> args) {
        List<List<String>> started = new ArrayList<>();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Cli cli = new Cli(new PrintStream(new ByteArrayOutputStream()), new PrintStream(err, true,
                StandardCharsets.UTF_8), started::add, started::add);

        assertThat(cli.check(args.toArray(new String[0]))).as("README command: %s", args).isEmpty();
        boolean longRunning = args.isEmpty() || args.get(0).startsWith("-") || args.get(0).equals("serve")
                || args.get(0).equals("headless") || args.get(0).equals("gui");
        if (longRunning) {
            assertThat(cli.run(args.toArray(new String[0]))).as(err.toString(StandardCharsets.UTF_8)).isZero();
            assertThat(started).as("the GUI or the server was started with the flags").hasSize(1);
        }
    }
}
