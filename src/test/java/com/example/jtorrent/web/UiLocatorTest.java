package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UiLocatorTest {

    @TempDir
    Path tmp;

    private Path site(String name) throws IOException {
        Path dir = Files.createDirectories(tmp.resolve(name));
        Files.writeString(dir.resolve("index.html"), "<html></html>");
        return dir;
    }

    @Test
    void theFolderTheUserNamedWinsOverEveryUsualPlace() throws IOException {
        Path named = site("named");
        Path usual = site("usual");

        assertThat(UiLocator.find(named, List.of(usual))).contains(named);
    }

    @Test
    void withoutOneTheFirstUsualPlaceThatHoldsAPageIsUsed() throws IOException {
        Path empty = Files.createDirectories(tmp.resolve("empty"));
        Path second = site("second");
        Path third = site("third");

        assertThat(UiLocator.find(null, List.of(tmp.resolve("missing"), empty, second, third))).contains(second);
    }

    @Test
    void whenNothingIsThereTheServerCarriesOnWithTheApiOnly() {
        assertThat(UiLocator.find(null, List.of(tmp.resolve("missing")))).isEmpty();
    }

    @Test
    void aNamedFolderWithoutAPageIsAnErrorThatSaysHowToBuildIt() throws IOException {
        Path empty = Files.createDirectories(tmp.resolve("empty"));

        assertThatThrownBy(() -> UiLocator.find(empty, List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("npm run build");
    }

    @Test
    void theUsualPlacesEndWithTheSourceCheckoutBuild() {
        assertThat(UiLocator.usualPlaces()).last().isEqualTo(Path.of("ui", "dist"));
    }
}
