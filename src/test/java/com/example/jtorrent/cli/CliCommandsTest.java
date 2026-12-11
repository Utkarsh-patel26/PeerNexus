package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.BencodeParser;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.support.FakeHttpTracker;
import com.example.jtorrent.support.FakeSeeder;
import com.example.jtorrent.support.TorrentFixture;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The user commands, run through the CLI against loopback fakes: nothing here is simulated. */
@Timeout(120)
class CliCommandsTest {

    private static final int PIECE = 32768;

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final Cli cli = new Cli(new PrintStream(outBytes, true, StandardCharsets.UTF_8),
            new PrintStream(errBytes, true, StandardCharsets.UTF_8), args -> { }, args -> { });

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private Path config() throws Exception {
        Path file = tempDir.resolve("cli-config.json");
        Files.writeString(file, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                + "\"stateDirectory\": \"" + tempDir.resolve("state").toString().replace("\\", "\\\\") + "\"}");
        return file;
    }

    @Test
    void createThenValidateRoundTripsTheTorrentTheCommandMade() throws Exception {
        Path source = Files.createDirectories(tempDir.resolve("my-files"));
        Files.write(source.resolve("a.bin"), new byte[40_000]);
        Files.write(source.resolve("b.bin"), new byte[70_000]);
        Path torrent = tempDir.resolve("out.torrent");

        int created = cli.run(new String[] {"create", source.toString(), torrent.toString(),
                "http://tracker.example.com/announce", "--add-tracker", "udp://t2.example.com:1337/announce",
                "--comment", "My release", "--piece-size", "32768", "--private"});

        assertThat(created).as(err()).isZero();
        assertThat(out()).contains("Info Hash");
        TorrentFile parsed = TorrentFile.parse(torrent.toFile());
        assertThat(parsed.pieceLength()).isEqualTo(32768);
        assertThat(parsed.totalLength()).isEqualTo(110_000);
        assertThat(parsed.files()).hasSize(2);
        assertThat(parsed.announceList().toString()).contains("tracker.example.com").contains("t2.example.com");
        assertThat(parsed.isPrivate()).isTrue();

        outBytes.reset();
        int validated = cli.run(new String[] {"validate-torrent", torrent.toString()});

        assertThat(validated).as(err()).isZero();
        assertThat(out()).contains(parsed.infoHashHex()).contains("Validation: OK").contains("a.bin").contains("b.bin");
        outBytes.reset();
        assertThat(cli.run(new String[] {"validate", torrent.toString()})).isZero();
    }

    @Test
    void createRefusesToOverwriteWithoutForceAndValidateRejectsGarbage() throws Exception {
        Path source = Files.write(tempDir.resolve("one.bin"), new byte[20_000]);
        Path torrent = tempDir.resolve("one.torrent");
        assertThat(cli.run(new String[] {"create", source.toString(), torrent.toString()})).isZero();

        assertThat(cli.run(new String[] {"create", source.toString(), torrent.toString()})).isNotZero();
        assertThat(err()).contains("already exists");
        assertThat(cli.run(new String[] {"create", source.toString(), torrent.toString(), "-f"})).isZero();

        Path garbage = Files.write(tempDir.resolve("bad.torrent"), "not bencode".getBytes());
        errBytes.reset();
        assertThat(cli.run(new String[] {"validate-torrent", garbage.toString()})).isNotZero();
        assertThat(err()).isNotBlank();
        assertThat(cli.run(new String[] {"validate-torrent", tempDir.resolve("missing.torrent").toString()}))
                .isNotZero();
    }

    @Test
    void downloadFetchesTheTorrentFromAPeerByteIdenticalAndExitsZero() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 4, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Path out = tempDir.resolve("out");

                int code = cli.run(new String[] {"download", fixture.torrentPath.toString(), out.toString(),
                        "--config", config().toString(), "--max-download", "4000"});

                assertThat(code).as(err()).isZero();
                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
                assertThat(out()).doesNotContainIgnoringCase("simulat");
            }
        }
    }

    @Test
    void theOutputFlagWorksInsteadOfThePositionalDirectory() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 2, PIECE,
                    tracker.announceUrl());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)) {
                tracker.returningPeers(seeder.address());
                Path out = tempDir.resolve("flag-out");

                int code = cli.run(new String[] {"download", fixture.torrentPath.toString(), "-o", out.toString(),
                        "-c", config().toString()});

                assertThat(code).as(err()).isZero();
                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
            }
        }
    }

    @Test
    void downloadOfAMissingTorrentFailsWithAMessage() {
        int code = cli.run(new String[] {"download", tempDir.resolve("nope.torrent").toString()});

        assertThat(code).isNotZero();
        assertThat(err()).contains("nope.torrent");
    }

    @Test
    void magnetResolvesTheMetadataFromAPeerOverBep9AndDownloadsTheContent() throws Exception {
        try (FakeHttpTracker tracker = new FakeHttpTracker().withInterval(1800)) {
            TorrentFixture fixture = TorrentFixture.create(Files.createDirectories(tempDir.resolve("src")), 3, PIECE,
                    tracker.announceUrl());
            byte[] info = BencodeParser.encode(fixture.torrent.infoMap());
            try (FakeSeeder seeder = new FakeSeeder(fixture.torrent.infoHash(), fixture.content, PIECE)
                    .withMetadata(info)) {
                tracker.returningPeers(seeder.address());
                String magnet = "magnet:?xt=urn:btih:" + fixture.torrent.infoHashHex().toLowerCase() + "&dn=payload.bin&tr="
                        + URLEncoder.encode(tracker.announceUrl(), StandardCharsets.UTF_8);
                Path out = tempDir.resolve("magnet-out");

                int code = cli.run(new String[] {"magnet", magnet, out.toString(), "--config", config().toString()});

                assertThat(code).as(err()).isZero();
                assertThat(Files.readAllBytes(out.resolve("payload.bin"))).isEqualTo(fixture.content);
                assertThat(List.of(info.length)).isNotEmpty();
            }
        }
    }
}
