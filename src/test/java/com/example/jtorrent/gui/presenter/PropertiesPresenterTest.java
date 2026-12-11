package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.storage.FilePriority;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PropertiesPresenterTest {

    @TempDir
    Path tempDir;

    private TorrentFile multiFile(boolean isPrivate) throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("album"));
        Random random = new Random(3);
        long[] lengths = {40_000, 100_000, 30_000};
        for (int i = 0; i < lengths.length; i++) {
            byte[] part = new byte[(int) lengths[i]];
            random.nextBytes(part);
            Files.write(root.resolve((char) ('a' + i) + ".bin"), part);
        }
        Path out = tempDir.resolve("album.torrent");
        new TorrentCreator.Builder()
                .addTracker("http://tracker.one.test/announce")
                .addTracker("http://tracker.two.test/announce")
                .setComment("Live recording, 2019")
                .setCreatedBy("Test Maker 2.1")
                .setPrivate(isPrivate)
                .setPieceSize(16384)
                .build()
                .createTorrent(root, out, null);
        return TorrentFile.parse(out.toFile());
    }

    @Test
    void showsEverythingTheTorrentSays() throws Exception {
        TorrentFile torrent = multiFile(false);
        Instant before = Instant.now().minus(Duration.ofMinutes(1));

        PropertiesPresenter.Properties p = PropertiesPresenter.describe(torrent, Path.of("C:/dl"), 3_000, 1_000,
                i -> i == 1 ? FilePriority.SKIP : FilePriority.NORMAL);

        assertThat(p.name()).isEqualTo("album");
        assertThat(p.infoHash()).isEqualTo(torrent.infoHashHex()).hasSize(40);
        assertThat(p.totalSize()).isEqualTo(170_000);
        assertThat(p.pieceCount()).isEqualTo(11);
        assertThat(p.pieceLength()).isEqualTo(16384);
        assertThat(p.savePath()).isEqualTo(Path.of("C:/dl").toString());
        assertThat(p.trackers()).containsExactly("http://tracker.one.test/announce", "http://tracker.two.test/announce");
        assertThat(p.createdBy()).isEqualTo("Test Maker 2.1");
        assertThat(p.comment()).isEqualTo("Live recording, 2019");
        assertThat(p.created()).isBetween(before, Instant.now().plusSeconds(60));
        assertThat(p.isPrivate()).isFalse();
        assertThat(p.ratio()).isEqualTo(3.0);
        assertThat(p.files()).containsExactly(
                new PropertiesPresenter.FileRow(0, "a.bin", 40_000, FilePriority.NORMAL),
                new PropertiesPresenter.FileRow(1, "b.bin", 100_000, FilePriority.SKIP),
                new PropertiesPresenter.FileRow(2, "c.bin", 30_000, FilePriority.NORMAL));
    }

    @Test
    void aPrivateTorrentIsMarkedPrivate() throws Exception {
        assertThat(PropertiesPresenter.describe(multiFile(true), Path.of("x"), 0, 0, i -> FilePriority.NORMAL)
                .isPrivate()).isTrue();
    }

    @Test
    void theRatioIsZeroUntilSomethingHasBeenDownloaded() throws Exception {
        TorrentFile torrent = multiFile(false);

        assertThat(PropertiesPresenter.describe(torrent, Path.of("x"), 500, 0, i -> FilePriority.NORMAL).ratio())
                .isZero();
        assertThat(PropertiesPresenter.describe(torrent, Path.of("x"), 500, 2000, i -> FilePriority.NORMAL).ratio())
                .isEqualTo(0.25);
    }

    @Test
    void aSingleFileTorrentListsItsOneFileUnderTheTorrentName() throws Exception {
        Path data = Files.write(tempDir.resolve("movie.mkv"), new byte[50_000]);
        Path out = tempDir.resolve("movie.torrent");
        new TorrentCreator.Builder().addTracker("http://t.test/a").setPieceSize(16384).build()
                .createTorrent(data, out, null);

        PropertiesPresenter.Properties p = PropertiesPresenter.describe(TorrentFile.parse(out.toFile()),
                Path.of("x"), 0, 0, i -> FilePriority.HIGH);

        assertThat(p.files()).containsExactly(new PropertiesPresenter.FileRow(0, "movie.mkv", 50_000, FilePriority.HIGH));
        assertThat(p.comment()).isEmpty();
    }

    @Test
    void priorityNamesAreWhatTheUserSees() {
        assertThat(PropertiesPresenter.label(FilePriority.SKIP)).isEqualTo("Skip");
        assertThat(PropertiesPresenter.label(FilePriority.LOW)).isEqualTo("Low");
        assertThat(PropertiesPresenter.label(FilePriority.NORMAL)).isEqualTo("Normal");
        assertThat(PropertiesPresenter.label(FilePriority.HIGH)).isEqualTo("High");
    }
}
