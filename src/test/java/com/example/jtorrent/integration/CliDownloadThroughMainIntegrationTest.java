package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.Main;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The program's real entry point: {@code Main.main("download", ...)} returns (exit code 0) with the file in place. */
class CliDownloadThroughMainIntegrationTest {

    private static final int PIECE = 16384;

    @TempDir
    Path tempDir;

    @Test
    @Timeout(180)
    void mainDownloadsATorrentFileAndReturnsNormally() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Path config = tempDir.resolve("config.json");
                Files.writeString(config, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                        + "\"stateDirectory\": \"" + tempDir.resolve("state").toString().replace("\\", "\\\\")
                        + "\"}", StandardCharsets.UTF_8);
                Path out = tempDir.resolve("out");

                // Main.main ends the process with System.exit for a non-zero code, so returning means success
                Main.main(new String[] {"download", fixture.torrentPath.toString(), out.toString(), "--config",
                        config.toString()});

                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
                assertThat(seeder.bytesServed()).isEqualTo(fixture.content.length);
            }
        }
    }
}
