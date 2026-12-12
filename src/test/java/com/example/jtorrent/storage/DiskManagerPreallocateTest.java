package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.FileEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The wanted files get their full length up front (sparse where the file system allows), the others are not made. */
class DiskManagerPreallocateTest {

    @TempDir
    Path tempDir;

    private final List<FileEntry> files = List.of(new FileEntry("album/a.bin", 1000),
            new FileEntry("album/b.bin", 2000), new FileEntry("album/c.bin", 500));

    @Test
    void wantedFilesGetTheirFullLengthAndUnwantedOnesAreNotCreated() throws Exception {
        try (DiskManager disk = new DiskManager(tempDir, files, 512, 7, 3500)) {
            disk.preallocate(file -> !file.path().endsWith("b.bin"));
        }

        assertThat(Files.size(tempDir.resolve("album/a.bin"))).isEqualTo(1000);
        assertThat(Files.size(tempDir.resolve("album/c.bin"))).isEqualTo(500);
        assertThat(tempDir.resolve("album/b.bin")).doesNotExist();
    }

    @Test
    void bytesAlreadyThereAreKeptAndALongerFileIsNeverCut() throws Exception {
        Files.createDirectories(tempDir.resolve("album"));
        Files.write(tempDir.resolve("album/a.bin"), new byte[] {5, 6, 7});
        Files.write(tempDir.resolve("album/c.bin"), new byte[800]);

        try (DiskManager disk = new DiskManager(tempDir, files, 512, 7, 3500)) {
            disk.preallocate(file -> true);
        }

        assertThat(Files.readAllBytes(tempDir.resolve("album/a.bin"))).hasSize(1000).startsWith(5, 6, 7);
        assertThat(Files.size(tempDir.resolve("album/c.bin"))).isEqualTo(800);
    }

    @Test
    void whatIsWrittenAfterwardsReadsBack() throws Exception {
        try (DiskManager disk = new DiskManager(tempDir, files, 512, 7, 3500)) {
            disk.preallocate(file -> true);
            disk.writeBlock(1, 0, new byte[] {1, 2, 3, 4});

            assertThat(disk.readBlock(1, 0, 4)).containsExactly(1, 2, 3, 4);
        }
    }
}
