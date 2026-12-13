package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.cli.Cli;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayServer;
import com.example.jtorrent.support.TorrentFixture;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code share <file>} on one side prints the link; {@code get <link>} on the other receives the file. */
class CliShareGetIntegrationTest {

    @TempDir
    Path tempDir;

    private Path config(String name, String relays) throws Exception {
        Path file = tempDir.resolve(name + ".json");
        Files.writeString(file, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                + "\"relays\": [" + relays + "], \"stateDirectory\": \""
                + tempDir.resolve(name + "-state").toString().replace("\\", "\\\\") + "\"}", StandardCharsets.UTF_8);
        return file;
    }

    @Test
    @Timeout(240)
    void aLinkPrintedByShareIsReceivedByGetAndTheReceiverSaysHowItReachedTheSender() throws Exception {
        try (RelayServer relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0)
                .webSocket(0, null, null).ipRates(0, 0))) {
            relay.start();
            Path file = tempDir.resolve("holiday.bin");
            byte[] content = new byte[3 * 1024 * 1024 + 123];
            new Random(5).nextBytes(content);
            Files.write(file, content);
            ByteArrayOutputStream senderOut = new ByteArrayOutputStream();
            Cli sender = new Cli(new PrintStream(senderOut, true, StandardCharsets.UTF_8),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), args -> { },
                    args -> { });
            Path senderConfig = config("sender", "\"ws://127.0.0.1:" + relay.webSocketPort() + "/relay\"");
            int[] senderCode = {-1};
            Thread senderThread = new Thread(() -> senderCode[0] = sender.run(new String[] {"share", file.toString(),
                "--config", senderConfig.toString()}), "cli-share");
            senderThread.start();
            try {
                await().atMost(Duration.ofSeconds(60)).until(() -> senderOut.toString(StandardCharsets.UTF_8)
                        .contains("Keep this running"));
                String printed = senderOut.toString(StandardCharsets.UTF_8);
                String link = printed.lines().filter(l -> l.startsWith("Link: ")).findFirst().orElseThrow()
                        .substring("Link: ".length()).trim();
                assertThat(link).startsWith("peernexus://");
                assertThat(printed).contains("Sharing holiday.bin").contains("Web link: ");
                await().atMost(Duration.ofSeconds(30)).until(() -> relay.registeredNodes() == 1);

                ByteArrayOutputStream receiverErr = new ByteArrayOutputStream();
                Cli receiver = new Cli(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                        new PrintStream(receiverErr, true, StandardCharsets.UTF_8), args -> { }, args -> { });
                Path out = tempDir.resolve("received");
                int code = receiver.run(new String[] {"get", link, out.toString(), "--config",
                    config("receiver", "").toString()});

                assertThat(code).isZero();
                assertThat(Files.readAllBytes(out.resolve("holiday.bin"))).isEqualTo(content);
                assertThat(receiverErr.toString(StandardCharsets.UTF_8)).contains("Connected to the sender via ");
            } finally {
                senderThread.interrupt();
                senderThread.join(30_000);
            }
            assertThat(senderCode[0]).as("share ends cleanly when interrupted").isZero();
        }
    }

    @Test
    @Timeout(60)
    void shareOfSomethingThatIsNotThereSaysSoAndReturns() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Cli cli = new Cli(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), args -> { }, args -> { });

        int code = cli.run(new String[] {"share", tempDir.resolve("nothing.bin").toString()});

        assertThat(code).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("Nothing to share");
    }
}
