package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.cli.Cli;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayServer;
import com.example.jtorrent.support.TorrentFixture;
import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code room create} on one side prints the invitations; {@code room join} and {@code room say} on others use them. */
class CliRoomIntegrationTest {

    @TempDir
    Path tempDir;

    private Path config(String name, String relays) throws Exception {
        Path file = tempDir.resolve(name + ".json");
        Files.writeString(file, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                + "\"relays\": [" + relays + "], \"stateDirectory\": \""
                + tempDir.resolve(name + "-state").toString().replace("\\", "\\\\") + "\"}", StandardCharsets.UTF_8);
        return file;
    }

    private static Cli cli(ByteArrayOutputStream out, ByteArrayOutputStream err, java.io.InputStream in) {
        return new Cli(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), args -> { }, args -> { }, in);
    }

    private static String text(ByteArrayOutputStream out) {
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    @Timeout(120)
    void aRoomMadeByTheCommandLineIsJoinedAndTalkedInFromOtherCommandLines() throws Exception {
        try (RelayServer relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0)
                .webSocket(0, null, null).ipRates(0, 0))) {
            relay.start();
            ByteArrayOutputStream hostOut = new ByteArrayOutputStream();
            ByteArrayOutputStream hostErr = new ByteArrayOutputStream();
            PipedOutputStream hostTyping = new PipedOutputStream();
            Cli host = cli(hostOut, hostErr, new PipedInputStream(hostTyping));
            Path hostConfig = config("host", "\"ws://127.0.0.1:" + relay.webSocketPort() + "/relay\"");
            int[] hostCode = {-1};
            Thread hostThread = new Thread(() -> hostCode[0] = host.run(new String[] {"room", "create", "--name",
                "Movie night", "--as", "Ada", "--config", hostConfig.toString()}), "cli-room-host");
            hostThread.start();
            try {
                await().atMost(Duration.ofSeconds(60))
                        .alias("the host prints its prompt")
                        .until(() -> text(hostOut).contains("Type a message") || text(hostErr).contains("Error"));
                assertThat(text(hostErr)).as("what the host printed to stderr").isEmpty();
                String link = text(hostOut).lines().map(String::strip).filter(l -> l.startsWith("peernexus://room/"))
                        .findFirst().orElseThrow();
                assertThat(text(hostOut)).contains("Room \"Movie night\" is open").contains("https://");

                // a guest with no relay of its own reaches the host through the relay the link names
                ByteArrayOutputStream bobOut = new ByteArrayOutputStream();
                ByteArrayOutputStream bobErr = new ByteArrayOutputStream();
                int said = cli(bobOut, bobErr, new java.io.ByteArrayInputStream(new byte[0])).run(new String[] {"room",
                    "say", link, "hello from a script", "--as", "Bob", "--config", config("bob", "").toString()});

                assertThat(said).as(text(bobErr)).isZero();
                await().atMost(Duration.ofSeconds(30)).until(() -> text(hostOut).contains("[Bob] hello from a script"));
                assertThat(text(hostOut)).contains("* Bob joined");
                await().atMost(Duration.ofSeconds(30)).until(() -> text(hostOut).contains("* Bob left"));

                // an interactive guest
                ByteArrayOutputStream carolOut = new ByteArrayOutputStream();
                ByteArrayOutputStream carolErr = new ByteArrayOutputStream();
                PipedOutputStream carolTyping = new PipedOutputStream();
                Cli carol = cli(carolOut, carolErr, new PipedInputStream(carolTyping));
                int[] carolCode = {-1};
                String carolConfig = config("carol", "").toString();
                Thread carolThread = new Thread(() -> carolCode[0] = carol.run(new String[] {"room", "join", link,
                    "--as", "Carol", "--config", carolConfig}), "cli-room-carol");
                carolThread.start();
                await().atMost(Duration.ofSeconds(60)).until(() -> text(carolOut).contains("Type a message"));
                assertThat(text(carolOut)).contains("Joined \"Movie night\"");
                hostTyping.write("welcome Carol\n/members\n".getBytes(StandardCharsets.UTF_8));
                hostTyping.flush();
                await().atMost(Duration.ofSeconds(30)).until(() -> text(carolOut).contains("[Ada] welcome Carol"));
                assertThat(text(hostOut)).contains("Carol").contains("(host)");
                carolTyping.write("thanks\n/react 🎉\n/leave\n".getBytes(StandardCharsets.UTF_8));
                carolTyping.flush();
                carolThread.join(30_000);
                assertThat(carolCode[0]).isZero();
                await().atMost(Duration.ofSeconds(30)).until(() -> text(hostOut).contains("[Carol] thanks")
                        && text(hostOut).contains("* Carol reacts 🎉") && text(hostOut).contains("* Carol left"));

                hostTyping.write("/leave\n".getBytes(StandardCharsets.UTF_8));
                hostTyping.flush();
                hostThread.join(30_000);
                assertThat(hostCode[0]).isZero();
            } finally {
                hostThread.interrupt();
                hostTyping.close();
            }
        }
    }

    @Test
    @Timeout(60)
    void aBrokenLinkAndAMissingRelayAreExplained() throws Exception {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = cli(new ByteArrayOutputStream(), err, new java.io.ByteArrayInputStream(new byte[0])).run(
                new String[] {"room", "join", "peernexus://room/NOPE", "--config", config("alone", "").toString()});

        assertThat(code).isEqualTo(1);
        assertThat(text(err)).contains("Error:");

        ByteArrayOutputStream err2 = new ByteArrayOutputStream();
        int created = cli(new ByteArrayOutputStream(), err2, new java.io.ByteArrayInputStream(new byte[0])).run(
                new String[] {"room", "create", "--config", config("norelay", "").toString()});

        assertThat(created).isEqualTo(1);
        assertThat(text(err2)).contains("needs a relay");
    }

    @Test
    @Timeout(30)
    void theRoomCommandChecksItsArguments() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Cli cli = cli(new ByteArrayOutputStream(), err, new java.io.ByteArrayInputStream(new byte[0]));

        assertThat(cli.run(new String[] {"room"})).isEqualTo(2);
        assertThat(cli.run(new String[] {"room", "dance"})).isEqualTo(2);
        assertThat(cli.run(new String[] {"room", "join"})).isEqualTo(2);
        assertThat(cli.run(new String[] {"room", "say", "peernexus://room/x"})).isEqualTo(2);
        assertThat(cli.run(new String[] {"room", "create", "--as"})).isEqualTo(2);
        assertThat(text(err)).contains("room needs create, join or say");
    }
}
