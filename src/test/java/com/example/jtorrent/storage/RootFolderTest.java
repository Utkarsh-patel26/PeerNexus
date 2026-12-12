package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RootFolderTest {

    private static final String NFC = Normalizer.normalize("café 日本", Normalizer.Form.NFC);
    private static final String NFD = Normalizer.normalize(NFC, Normalizer.Form.NFD);
    private static final Path OUT = Path.of("downloads");

    @Test
    void theNamesReallyDifferInBytes() {
        assertThat(NFC).isNotEqualTo(NFD);
    }

    @Test
    void aFolderTheSystemListsDecomposedIsTheSenderComposedFolder() {
        Path found = RootFolder.resolve(OUT, NFC, directory -> List.of("other", NFD));

        assertThat(found).isEqualTo(OUT.resolve(NFD));
    }

    @Test
    void aFolderListedComposedWhenTheSenderNameIsDecomposedIsFoundToo() {
        Path found = RootFolder.resolve(OUT, NFD, directory -> List.of(NFC));

        assertThat(found).isEqualTo(OUT.resolve(NFC));
    }

    @Test
    void anExactMatchWinsOverAnEquivalentOne() {
        Path found = RootFolder.resolve(OUT, NFC, directory -> List.of(NFD, NFC));

        assertThat(found).isEqualTo(OUT.resolve(NFC));
    }

    @Test
    void withNoSuchFolderTheSendersNameIsUsed() {
        assertThat(RootFolder.resolve(OUT, NFC, directory -> List.of("unrelated", "caf"))).isEqualTo(OUT.resolve(NFC));
        assertThat(RootFolder.resolve(OUT, NFC, directory -> List.of())).isEqualTo(OUT.resolve(NFC));
    }

    @Test
    void aDifferentNameThatOnlyLooksSimilarIsNotTaken() {
        assertThat(RootFolder.resolve(OUT, "cafe", directory -> List.of(NFD))).isEqualTo(OUT.resolve("cafe"));
    }

    @Test
    void theSystemListerReadsFoldersAndIgnoresFilesAndMissingDirectories(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve("holiday"));
        Files.createDirectories(tempDir.resolve(NFD));
        Files.writeString(tempDir.resolve("notes.txt"), "x");

        assertThat(RootFolder.system().folderNames(tempDir)).containsExactlyInAnyOrder("holiday", NFD);
        assertThat(RootFolder.system().folderNames(tempDir.resolve("missing"))).isEmpty();
    }
}
