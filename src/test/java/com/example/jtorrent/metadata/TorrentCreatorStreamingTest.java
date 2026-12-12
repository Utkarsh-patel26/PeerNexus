package com.example.jtorrent.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TorrentCreatorStreamingTest {

    @TempDir
    Path dir;

    private static byte[] randomBytes(int length, long seed) {
        byte[] data = new byte[length];
        new Random(seed).nextBytes(data);
        return data;
    }

    @Test
    void pieceSizeTable() {
        long kib = 1024;
        long mib = 1024 * kib;
        long gib = 1024 * mib;
        assertThat(PieceSizes.forTotalLength(0)).isEqualTo(16 * 1024);
        assertThat(PieceSizes.forTotalLength(1)).isEqualTo(16 * 1024);
        assertThat(PieceSizes.forTotalLength(1 * mib)).isEqualTo(16 * 1024);
        assertThat(PieceSizes.forTotalLength(100 * mib)).isEqualTo(128 * 1024);
        assertThat(PieceSizes.forTotalLength(gib)).isEqualTo(1024 * 1024);
        assertThat(PieceSizes.forTotalLength(4 * gib)).isEqualTo(4 * 1024 * 1024);
        assertThat(PieceSizes.forTotalLength(20 * gib)).isEqualTo(16 * 1024 * 1024);
        assertThat(PieceSizes.forTotalLength(100 * gib)).isEqualTo(16 * 1024 * 1024);
        assertThat(PieceSizes.forTotalLength(Long.MAX_VALUE)).isEqualTo(16 * 1024 * 1024);
        assertThatThrownBy(() -> PieceSizes.forTotalLength(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pieceSizeIsAPowerOfTwoWithAboutAThousandPiecesWhereTheRangeAllowsIt() {
        for (long total = 30L * 1024 * 1024; total < 24L * 1024 * 1024 * 1024; total = total * 11 / 10 + 1) {
            int size = PieceSizes.forTotalLength(total);
            assertThat(Integer.bitCount(size)).as("power of two for " + total).isEqualTo(1);
            long pieces = (total + size - 1) / size;
            assertThat(pieces).as("pieces for " + total).isBetween(700L, 1500L);
        }
    }

    @Test
    void theHashesAreWhatAnIndependentComputationGives() throws Exception {
        byte[] data = randomBytes(3 * 65536 + 777, 11);
        Path file = Files.write(dir.resolve("data.bin"), data);
        Path torrent = dir.resolve("data.torrent");

        new TorrentCreator.Builder().setPieceSize(65536).build().createTorrent(file, torrent, null);

        TorrentFile parsed = TorrentFile.parse(torrent.toFile());
        assertThat(parsed.pieces()).hasSize(4);
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        for (int i = 0; i < 4; i++) {
            int from = i * 65536;
            int to = Math.min(data.length, from + 65536);
            assertThat(parsed.pieces().get(i)).as("piece " + i)
                    .isEqualTo(sha1.digest(java.util.Arrays.copyOfRange(data, from, to)));
        }
    }

    @Test
    void aFolderKeepsNestedPathsUnicodeNamesAndEmptyFilesAndWarnsAboutEmptyFolders() throws Exception {
        Path root = Files.createDirectories(dir.resolve("My Share ünï"));
        Files.write(Files.createDirectories(root.resolve("a/b")).resolve("deep.bin"), randomBytes(40_000, 1));
        Files.write(root.resolve("日本語.txt"), "hello".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("empty.dat"), new byte[0]);
        Files.createDirectories(root.resolve("nothing/here"));
        Path torrent = dir.resolve("s.torrent");

        TorrentCreator creator = new TorrentCreator.Builder().setPieceSize(16384).build();
        creator.createTorrent(root, torrent, null);

        TorrentFile parsed = TorrentFile.parse(torrent.toFile());
        assertThat(parsed.name()).isEqualTo("My Share ünï");
        assertThat(parsed.isMultiFile()).isTrue();
        List<String> paths = new ArrayList<>();
        for (FileEntry entry : parsed.files()) {
            paths.add(entry.path().replace('\\', '/') + ":" + entry.length());
        }
        assertThat(paths).containsExactlyInAnyOrder("a/b/deep.bin:40000", "日本語.txt:5", "empty.dat:0");
        assertThat(parsed.totalLength()).isEqualTo(40_005);
        assertThat(creator.warnings()).anyMatch(w -> w.contains("nothing") && w.contains("empty folder"));
    }

    @Test
    void symbolicLinksAreSkippedWithAWarning() throws Exception {
        Path root = Files.createDirectories(dir.resolve("share"));
        Files.write(root.resolve("real.bin"), randomBytes(20_000, 2));
        Files.write(root.resolve("link.bin"), randomBytes(20_000, 3));
        Files.write(Files.createDirectories(root.resolve("linked-dir")).resolve("inside.bin"), new byte[10]);
        TorrentCreator.AttributeReader reader = path -> {
            BasicFileAttributes real = Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            String name = path.getFileName().toString();
            if (name.equals("link.bin") || name.equals("linked-dir")) {
                return new LinkAttributes(real);
            }
            return real;
        };
        Path torrent = dir.resolve("s.torrent");

        TorrentCreator creator = new TorrentCreator.Builder().setPieceSize(16384).setAttributeReader(reader).build();
        creator.createTorrent(root, torrent, null);

        TorrentFile parsed = TorrentFile.parse(torrent.toFile());
        assertThat(parsed.files()).extracting(FileEntry::path).containsExactly("real.bin");
        assertThat(parsed.totalLength()).isEqualTo(20_000);
        assertThat(creator.warnings()).anyMatch(w -> w.contains("link.bin") && w.contains("symbolic link"))
                .anyMatch(w -> w.contains("linked-dir") && w.contains("symbolic link"));
    }

    @Test
    void cancellingStopsTheHashingAndWritesNothing() throws Exception {
        Path file = Files.write(dir.resolve("big.bin"), randomBytes(1_000_000, 4));
        Path torrent = dir.resolve("big.torrent");
        AtomicInteger reports = new AtomicInteger();
        TorrentCreator creator = new TorrentCreator.Builder().setPieceSize(16384)
                .setCancellation(() -> reports.get() >= 3).build();

        assertThatThrownBy(() -> creator.createTorrent(file, torrent, (done, total, status) -> reports.incrementAndGet()))
                .isInstanceOf(TorrentCreator.CancelledException.class);

        assertThat(torrent).doesNotExist();
        try (var listing = Files.list(dir)) {
            assertThat(listing.map(p -> p.getFileName().toString())).containsExactly("big.bin");
        }
    }

    @Test
    void progressIsMonotonicAndEndsAtTheTotal() throws Exception {
        Path file = Files.write(dir.resolve("p.bin"), randomBytes(500_000, 5));
        List<Long> seen = new ArrayList<>();

        new TorrentCreator.Builder().setPieceSize(16384).build().createTorrent(file, dir.resolve("p.torrent"),
                (done, total, status) -> seen.add(done));

        assertThat(seen).isNotEmpty().isSorted();
        assertThat(seen.get(seen.size() - 1)).isEqualTo(500_000L);
    }

    @Test
    void aFileThatChangesWhileItIsHashedFailsTheCreationInsteadOfMakingAWrongTorrent() throws Exception {
        Path root = Files.createDirectories(dir.resolve("share"));
        Files.write(root.resolve("a.bin"), randomBytes(200_000, 6));
        Path second = Files.write(root.resolve("b.bin"), randomBytes(200_000, 7));
        AtomicInteger reports = new AtomicInteger();

        assertThatThrownBy(() -> new TorrentCreator.Builder().setPieceSize(16384).build().createTorrent(root,
                dir.resolve("s.torrent"), (done, total, status) -> {
                    if (reports.incrementAndGet() == 2) {
                        try (RandomAccessFile raf = new RandomAccessFile(second.toFile(), "rw")) {
                            raf.setLength(150_000);
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                })).isInstanceOf(IOException.class).hasMessageContaining("changed while").hasMessageContaining("b.bin");
        assertThat(dir.resolve("s.torrent")).doesNotExist();
    }

    /** A regular file that claims to be a symbolic link. */
    private record LinkAttributes(BasicFileAttributes real) implements BasicFileAttributes {
        public java.nio.file.attribute.FileTime lastModifiedTime() {
            return real.lastModifiedTime();
        }

        public java.nio.file.attribute.FileTime lastAccessTime() {
            return real.lastAccessTime();
        }

        public java.nio.file.attribute.FileTime creationTime() {
            return real.creationTime();
        }

        public boolean isRegularFile() {
            return false;
        }

        public boolean isDirectory() {
            return false;
        }

        public boolean isSymbolicLink() {
            return true;
        }

        public boolean isOther() {
            return false;
        }

        public long size() {
            return real.size();
        }

        public Object fileKey() {
            return null;
        }
    }
}
