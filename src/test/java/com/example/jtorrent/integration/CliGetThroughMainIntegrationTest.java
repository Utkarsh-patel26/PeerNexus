package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.Main;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code Main.main("get", link, dir)}: the link names a sender's address; the file arrives and the command returns. */
class CliGetThroughMainIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void getReceivesTheFileFromTheAddressInTheLink() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).noise(com.example.jtorrent.support.TestIdentity.sender(tempDir))
                    .withMetadata(fixture.torrent.infoBytes())) {
                String link = ShareLink.of(fixture.torrent.infoHash(), com.example.jtorrent.support.TestIdentity.sender(tempDir).nodeId(), List.<URI>of(),
                        List.of("127.0.0.1:" + seeder.address().getPort()), "payload.bin", fixture.content.length, null)
                        .toPeerNexusUri();
                Path config = tempDir.resolve("config.json");
                Files.writeString(config, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                        + "\"stateDirectory\": \"" + tempDir.resolve("state").toString().replace("\\", "\\\\")
                        + "\"}", StandardCharsets.UTF_8);
                Path out = tempDir.resolve("out");

                int code = Main.run(new String[] {"get", link, out.toString(), "--config", config.toString()});

                assertThat(code).as("exit code of the program's entry point").isZero();

                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
            }
        }
    }
}
