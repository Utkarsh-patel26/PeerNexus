package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.parser.FileEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiskManagerClosedTest {

    @TempDir
    Path dir;

    private DiskManager open() throws IOException {
        return new DiskManager(dir, List.of(new FileEntry("data.bin", 32)), 16, 2, 32);
    }

    @Test
    void plainCloseLetsALaterAccessReopenTheFileForARecheck() throws Exception {
        DiskManager disk = open();
        disk.writeBlock(0, 0, new byte[16]);
        disk.close();

        assertThat(disk.readBlock(0, 0, 16)).hasSize(16);
        disk.close();
    }

    @Test
    void afterCloseForGoodNothingReopensTheFile() throws Exception {
        DiskManager disk = open();
        disk.writeBlock(0, 0, new byte[] {1, 2, 3, 4});
        disk.closeForGood();

        assertThatThrownBy(() -> disk.writeBlock(1, 0, new byte[16])).isInstanceOf(IOException.class)
                .hasMessageContaining("closed");
        assertThatThrownBy(() -> disk.readBlock(0, 0, 4)).isInstanceOf(IOException.class)
                .hasMessageContaining("closed");
        // nothing holds the file any more: it can be deleted even on Windows
        Files.delete(dir.resolve("data.bin"));
        assertThat(dir.resolve("data.bin")).doesNotExist();
    }
}
