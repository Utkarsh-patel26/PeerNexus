package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.cli.Cli;
import com.example.jtorrent.gui.presenter.TorrentCreationPresenter.Form;
import com.example.jtorrent.gui.presenter.TorrentCreationPresenter.Result;
import com.example.jtorrent.parser.TorrentFile;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The creator dialog's logic: what it makes must be a torrent the validate command accepts, for the same content. */
class TorrentCreationPresenterTest {

    @TempDir
    Path tempDir;

    private Path source() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("share"));
        Files.write(dir.resolve("a.bin"), new byte[50_000]);
        Files.write(dir.resolve("b.bin"), new byte[30_000]);
        return dir;
    }

    @Test
    void theTorrentItWritesIsValidAndDescribesTheContentTrackersAndOptions() throws Exception {
        Path output = tempDir.resolve("share.torrent");
        List<String> steps = new ArrayList<>();

        Result result = TorrentCreationPresenter.create(new Form(source().toString(), output.toString(),
                "http://one.example/announce\n\n  udp://two.example:1337/announce  \n", "A comment", "PeerNexus test", true,
                "32 KB"), (current, total, status) -> steps.add(status));

        assertThat(result.ok()).as(result.message()).isTrue();
        TorrentFile torrent = TorrentFile.parse(output.toFile());
        assertThat(result.infoHash()).isEqualTo(torrent.infoHashHex().toUpperCase());
        assertThat(torrent.totalLength()).isEqualTo(80_000);
        assertThat(torrent.pieceLength()).isEqualTo(32 * 1024);
        assertThat(torrent.files()).hasSize(2);
        assertThat(torrent.isPrivate()).isTrue();
        assertThat(torrent.announceList().toString()).contains("one.example").contains("two.example");
        assertThat(steps).isNotEmpty();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Cli cli = new Cli(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), a -> { }, a -> { });
        assertThat(cli.run(new String[] {"validate-torrent", output.toString()})).as(err.toString()).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("Validation: OK").contains(torrent.infoHashHex());
    }

    @Test
    void aSingleFileWithAutomaticPieceSizeAndNoTrackersOrCommentIsStillValid() throws Exception {
        Path file = Files.write(tempDir.resolve("one.bin"), new byte[10_000]);
        Path output = tempDir.resolve("one.torrent");

        Result result = TorrentCreationPresenter.create(new Form(file.toString(), output.toString(), "", "  ", "",
                false, "Auto (recommended)"), (c, t, s) -> { });

        assertThat(result.ok()).as(result.message()).isTrue();
        TorrentFile torrent = TorrentFile.parse(output.toFile());
        assertThat(torrent.totalLength()).isEqualTo(10_000);
        assertThat(torrent.isPrivate()).isFalse();
    }

    @Test
    void missingInputOutputOrAnUnreadablePathAreReportedAndNothingIsWritten() throws Exception {
        Path output = tempDir.resolve("never.torrent");

        Result noInput = TorrentCreationPresenter.create(new Form("", output.toString(), "", "", "", false,
                "Auto (recommended)"), (c, t, s) -> { });
        Result noOutput = TorrentCreationPresenter.create(new Form(source().toString(), "  ", "", "", "", false,
                "Auto (recommended)"), (c, t, s) -> { });
        Result missing = TorrentCreationPresenter.create(new Form(tempDir.resolve("nope").toString(),
                output.toString(), "", "", "", false, "Auto (recommended)"), (c, t, s) -> { });

        assertThat(noInput.ok()).isFalse();
        assertThat(noInput.message()).contains("input");
        assertThat(noOutput.ok()).isFalse();
        assertThat(noOutput.message()).contains("output");
        assertThat(missing.ok()).isFalse();
        assertThat(missing.message()).contains("does not exist");
        assertThat(output).doesNotExist();
    }

    @Test
    void pieceSizeLabelsAreReadInKilobytesAndMegabytes() {
        assertThat(TorrentCreationPresenter.parsePieceSize("Auto (recommended)")).isZero();
        assertThat(TorrentCreationPresenter.parsePieceSize("16 KB")).isEqualTo(16 * 1024);
        assertThat(TorrentCreationPresenter.parsePieceSize("512 KB")).isEqualTo(512 * 1024);
        assertThat(TorrentCreationPresenter.parsePieceSize("4 MB")).isEqualTo(4 * 1024 * 1024);
        assertThat(TorrentCreationPresenter.parsePieceSize("garbage")).isEqualTo(-1);
    }
}
