package com.example.jtorrent.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The commands that would be run; no window is ever opened. */
class FileManagerTest {

    @TempDir
    Path dir;

    private final List<List<String>> launched = new ArrayList<>();

    private FileManager on(String os, boolean display) {
        return new FileManager(os, display, "C:\\Windows", launched::add);
    }

    private List<String> last() {
        return launched.get(launched.size() - 1);
    }

    @Test
    void windowsOpensAFolderAndOnlyHighlightsAFile() throws Exception {
        Path folder = Files.createDirectory(dir.resolve("Sérié, saison 1"));
        Path file = Files.writeString(folder.resolve("run me.exe"), "x");

        on("Windows 11", false).show(folder);
        assertThat(last()).containsExactly("C:\\Windows\\explorer.exe", "\"" + folder + "\"");

        on("Windows 11", false).show(file);
        assertThat(last()).as("a downloaded program is selected, never started")
                .containsExactly("C:\\Windows\\explorer.exe", "/select,", "\"" + file + "\"");
    }

    @Test
    void windowsNeverOpensAFolderNamedLikeAShellObject() throws Exception {
        Path folder = Files.createDirectory(dir.resolve("x.{20D04FE0-3AEA-1069-A2D8-08002B30309D}"));

        on("Windows 11", false).show(folder);

        assertThat(last()).contains("/select,");
    }

    @Test
    void macOsAlwaysRevealsSoThatABundleIsNotLaunched() throws Exception {
        Path bundle = Files.createDirectory(dir.resolve("Thing.app"));

        on("Mac OS X", false).show(bundle);

        assertThat(last()).containsExactly("/usr/bin/open", "-R", bundle.toString());
    }

    @Test
    void linuxOpensTheFolderThatHoldsAFile() throws Exception {
        Path file = Files.writeString(dir.resolve("movie.mkv"), "x");

        on("Linux", true).show(file);

        assertThat(last()).containsExactly("xdg-open", dir.toString());
    }

    @Test
    void missingPathsAndSystemsWithoutAFileManagerSayWhy() throws Exception {
        assertThatThrownBy(() -> on("Windows 11", false).show(dir.resolve("gone")))
                .isInstanceOf(IOException.class).hasMessageContaining("Not found on disk");
        assertThatThrownBy(() -> on("Linux", false).show(dir))
                .isInstanceOf(IOException.class).hasMessageContaining(dir.toString());
        assertThat(launched).isEmpty();
    }
}
