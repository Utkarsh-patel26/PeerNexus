package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.cli.Cli;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.support.TestIdentity;
import com.example.jtorrent.support.TorrentFixture;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A sender nobody can reach and no relay to go through: the command says so instead of hanging. */
class UnreachableSenderIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    @Timeout(120)
    void aLinkWithNoRelayToASenderThatDoesNotAnswerFailsWithAMessageThatNamesTheRelayWithinTheTimeout()
            throws Exception {
        int closedPort = TorrentFixture.freePort();
        String link = ShareLink.of(new byte[20], TestIdentity.sender(tempDir).nodeId(), List.<URI>of(),
                List.of("127.0.0.1:" + closedPort), "movie.bin", 1000, null).toPeerNexusUri();
        Path config = tempDir.resolve("config.json");
        Files.writeString(config, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, \"metadataConnectRetries\": 0, "
                + "\"stateDirectory\": \"" + tempDir.resolve("state").toString().replace("\\", "\\\\") + "\"}",
                StandardCharsets.UTF_8);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Cli cli = new Cli(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), args -> { }, args -> { });
        long started = System.nanoTime();

        int code = cli.run(new String[] {"get", link, tempDir.resolve("out").toString(), "--config",
                config.toString()});

        assertThat(code).isNotZero();
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("Can't reach the sender").contains("relay");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).as("it did not hang")
                .isLessThan(Duration.ofSeconds(90));
    }
}
