package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.cli.Cli;
import com.example.jtorrent.share.ShareLink;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code peernexus get <link> --files}: shows the list, reads the choice, downloads only that. */
class CliGetFilesIntegrationTest {

    private static final int PIECE = 16384;
    private static final long[] LENGTHS = {40_000, 100_000, 60_000};

    @TempDir
    Path tempDir;

    private Path config() throws Exception {
        Path config = tempDir.resolve("config.json");
        Files.writeString(config, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                + "\"stateDirectory\": \"" + tempDir.resolve("state").toString().replace("\\", "\\\\") + "\"}",
                StandardCharsets.UTF_8);
        return config;
    }

    @Test
    @Timeout(180)
    void theListIsShownTheChoiceIsReadAndOnlyTheChosenFilesAreDownloaded() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                    LENGTHS, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).noise(com.example.jtorrent.support.TestIdentity.sender(tempDir))
                    .withMetadata(fixture.torrent.infoBytes())) {
                String link = ShareLink.of(fixture.torrent.infoHash(), com.example.jtorrent.support.TestIdentity.sender(tempDir).nodeId(), List.<URI>of(),
                        List.of("127.0.0.1:" + seeder.address().getPort()), "album", fixture.content.length, null)
                        .toPeerNexusUri();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ByteArrayOutputStream err = new ByteArrayOutputStream();
                Cli cli = new Cli(new PrintStream(out, true, StandardCharsets.UTF_8),
                        new PrintStream(err, true, StandardCharsets.UTF_8), args -> { }, args -> { },
                        new ByteArrayInputStream("1,3\n".getBytes(StandardCharsets.UTF_8)));
                Path dest = tempDir.resolve("out");

                int code = cli.run(new String[] {"get", link, dest.toString(), "--files", "--config",
                        config().toString()});

                String shown = out.toString(StandardCharsets.UTF_8);
                assertThat(code).as(err.toString(StandardCharsets.UTF_8)).isZero();
                assertThat(shown).contains("1) a.bin  (39.1 KB)").contains("2) b.bin  (97.7 KB)")
                        .contains("3) c.bin  (58.6 KB)");
                byte[] a = java.util.Arrays.copyOfRange(fixture.content, 0, (int) LENGTHS[0]);
                byte[] c = java.util.Arrays.copyOfRange(fixture.content, (int) (LENGTHS[0] + LENGTHS[1]),
                        fixture.content.length);
                assertThat(Files.readAllBytes(dest.resolve("album").resolve("a.bin"))).isEqualTo(a);
                assertThat(Files.readAllBytes(dest.resolve("album").resolve("c.bin"))).isEqualTo(c);
                assertThat(seeder.bytesServed()).as("file 2 was not asked for").isLessThan(fixture.content.length);
            }
        }
    }

    @Test
    @Timeout(120)
    void aChoiceThatIsNotAFileIsAskedAgainInsteadOfDownloadingEverything() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.createMultiFile(Files.createDirectories(tempDir.resolve("src")),
                    LENGTHS, PIECE, tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE).noise(com.example.jtorrent.support.TestIdentity.sender(tempDir))
                    .withMetadata(fixture.torrent.infoBytes())) {
                String link = ShareLink.of(fixture.torrent.infoHash(), com.example.jtorrent.support.TestIdentity.sender(tempDir).nodeId(), List.<URI>of(),
                        List.of("127.0.0.1:" + seeder.address().getPort()), "album", fixture.content.length, null)
                        .toPeerNexusUri();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Cli cli = new Cli(new PrintStream(out, true, StandardCharsets.UTF_8),
                        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), args -> { },
                        args -> { }, new ByteArrayInputStream("9\n2\n".getBytes(StandardCharsets.UTF_8)));

                int code = cli.run(new String[] {"get", link, tempDir.resolve("out").toString(), "--files",
                        "--config", config().toString()});

                assertThat(code).isZero();
                assertThat(out.toString(StandardCharsets.UTF_8)).contains("There is no file 9");
            }
        }
    }

    @Test
    void theFlagBelongsToGetOnly() {
        Cli cli = new Cli(new PrintStream(new ByteArrayOutputStream()), new PrintStream(new ByteArrayOutputStream()),
                args -> { }, args -> { });

        assertThat(cli.check(new String[] {"get", "peernexus://s/x", "--files"})).isEmpty();
        assertThat(cli.check(new String[] {"download", "a.torrent", "--files"})).isPresent();
    }
}
