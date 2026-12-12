package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.FileEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A file shared as it is on the sender's disk is found under the name it has there, even if a receiver would rename. */
class DiskManagerOriginalNameTest {

    @TempDir
    Path tempDir;

    private static final String DECOMPOSED = "café.bin";
    private static final String COMPOSED = "café.bin";

    private static FileEntry renamed() {
        return new FileEntry(List.of(COMPOSED), List.of(DECOMPOSED.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                4, List.of(DECOMPOSED));
    }

    @Test
    void aFileThatExistsUnderItsOriginalNameIsReadFromThere() throws Exception {
        Files.write(tempDir.resolve(DECOMPOSED), new byte[] {1, 2, 3, 4});

        try (DiskManager disk = new DiskManager(tempDir, List.of(renamed()), 4, 1, 4)) {
            assertThat(disk.readBlock(0, 0, 4)).containsExactly(1, 2, 3, 4);
        }
    }

    @Test
    void withNothingOnDiskTheSafeNameIsWritten() throws Exception {
        try (DiskManager disk = new DiskManager(tempDir, List.of(renamed()), 4, 1, 4)) {
            disk.writeBlock(0, 0, new byte[] {9, 9, 9, 9});
        }

        try (var names = Files.list(tempDir)) {
            assertThat(names.map(p -> p.getFileName().toString()).toList()).containsExactly(COMPOSED);
        }
    }
}
