package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

import com.example.jtorrent.parser.BencodeParser;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.PathSanitizer;
import com.example.jtorrent.parser.TorrentFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiskManagerPathTest {

  @TempDir
  Path temporary;

  @Test
  void rejectsAnExistingDirectoryAsAPayloadFile() throws IOException {
    Path download = Files.createDirectory(temporary.resolve("download"));
    Path existing = Files.createDirectory(download.resolve("data"));
    try (DiskManager disk = disk(download, "data")) {
      assertThatIOException().isThrownBy(() -> disk.preallocate(file -> true)).withMessageContaining("regular file");
      assertThatIOException().isThrownBy(() -> disk.writeBlock(0, 0, new byte[1])).withMessageContaining("regular file");
    }
    assertThat(existing).isEmptyDirectory();
  }

  @Test
  void directoryAliasesOutsideTheDownloadAreRefusedBeforeCreatingSubdirectories() throws Exception {
    Path download = Files.createDirectory(temporary.resolve("download"));
    Path elsewhere = Files.createDirectory(temporary.resolve("elsewhere"));
    linkDirectory(download.resolve("alias"), elsewhere);

    assertThatIOException().isThrownBy(() -> disk(download, "alias/subfolder/data"))
        .withMessageContaining("download directory");
    assertThat(elsewhere).isEmptyDirectory();
  }

  @Test
  void aDirectoryAliasInstalledAfterPreparationIsCheckedAtOpen() throws Exception {
    Path download = Files.createDirectory(temporary.resolve("download"));
    Path elsewhere = Files.createDirectory(temporary.resolve("elsewhere"));
    try (DiskManager disk = disk(download, "folder/data")) {
      Files.delete(download.resolve("folder"));
      linkDirectory(download.resolve("folder"), elsewhere);
      assertThatIOException().isThrownBy(() -> disk.preallocate(file -> true)).withMessageContaining("download directory");
      assertThatIOException().isThrownBy(() -> disk.writeBlock(0, 0, new byte[1])).withMessageContaining("download directory");
    }
    assertThat(elsewhere).isEmptyDirectory();
  }

  @Test
  void twoEntriesForOneOriginalNameKeepSeparateData() throws Exception {
    Map<String, Object> entry = Map.of("length", 1L, "path", List.of("sample.bin"));
    byte[] info = BencodeParser.encode(Map.of("name", "files", "piece length", 1L,
        "pieces", new byte[40], "files", List.of(entry, entry)));
    TorrentFile torrent = TorrentFile.parseInfoDict(info, List.of(), PathSanitizer.TargetOs.current());
    try (DiskManager disk = new DiskManager(temporary, torrent.files(), 1, 2, 2)) {
      disk.writeBlock(0, 0, new byte[] {3});
      disk.writeBlock(1, 0, new byte[] {7});
      assertThat(disk.readBlock(0, 0, 1)).containsExactly(3);
      assertThat(disk.readBlock(1, 0, 1)).containsExactly(7);
    }
  }

  private DiskManager disk(Path download, String name) throws IOException {
    return new DiskManager(download, List.of(new FileEntry(name, 1)), 1, 1, 1);
  }

  private static void linkDirectory(Path link, Path target) throws Exception {
    try {
      Files.createSymbolicLink(link, target);
    } catch (UnsupportedOperationException | IOException unsupported) {
      if (!System.getProperty("os.name").startsWith("Windows")) {
        throw unsupported;
      }
      Process mklink = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
          .redirectErrorStream(true).start();
      String output = new String(mklink.getInputStream().readAllBytes(), java.nio.charset.Charset.defaultCharset());
      assertThat(mklink.waitFor()).as(output).isZero();
    }
  }
}
