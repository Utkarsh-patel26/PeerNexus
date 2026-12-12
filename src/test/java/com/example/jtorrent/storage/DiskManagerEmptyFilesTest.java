package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.FileEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiskManagerEmptyFilesTest {

    @TempDir
    Path tempDir;

    @Test
    void anEmptyFileOfTheTorrentExistsAsSoonAsTheDiskManagerIsOpen() throws Exception {
        List<FileEntry> files = List.of(
                new FileEntry(List.of("album", "empty.txt"), List.of("album".getBytes(), "empty.txt".getBytes()), 0),
                new FileEntry(List.of("album", "data.bin"), List.of("album".getBytes(), "data.bin".getBytes()), 100));

        try (DiskManager disk = new DiskManager(tempDir, files, 64, 2, 100)) {
            assertThat(tempDir.resolve("album").resolve("empty.txt")).exists().isRegularFile();
            assertThat(Files.size(tempDir.resolve("album").resolve("empty.txt"))).isZero();
        }
    }

    @Test
    void anExistingEmptyFileIsLeftAlone() throws Exception {
        Path existing = Files.createDirectories(tempDir.resolve("album")).resolve("empty.txt");
        Files.write(existing, new byte[0]);
        long before = Files.getLastModifiedTime(existing).toMillis();
        List<FileEntry> files = List.of(
                new FileEntry(List.of("album", "empty.txt"), List.of("album".getBytes(), "empty.txt".getBytes()), 0),
                new FileEntry(List.of("album", "data.bin"), List.of("album".getBytes(), "data.bin".getBytes()), 100));

        try (DiskManager disk = new DiskManager(tempDir, files, 64, 2, 100)) {
            assertThat(Files.getLastModifiedTime(existing).toMillis()).isEqualTo(before);
        }
    }
}
