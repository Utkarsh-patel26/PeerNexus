package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The version is written once, in {@code VERSION}; every file that holds one agrees with it (scripts/set-version.py). */
class VersionSourceTest {

    private static String read(String file) throws IOException {
        return Files.readString(Path.of(file), StandardCharsets.UTF_8);
    }

    private static String first(String text, String regex) {
        Matcher matcher = Pattern.compile(regex, Pattern.DOTALL).matcher(text);
        assertThat(matcher.find()).as(regex).isTrue();
        return matcher.group(1);
    }

    private static String version() throws IOException {
        return read("VERSION").trim();
    }

    @Test
    void theVersionFileHoldsAVersion() throws IOException {
        assertThat(version()).matches("\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.-]+)?");
    }

    @Test
    void everyPlaceThatHoldsAVersionAgreesWithIt() throws IOException {
        String version = version();
        assertThat(first(read("pom.xml"), "<artifactId>jtorrent-cli</artifactId>\\s*<version>([^<]+)</version>"))
                .as("pom.xml").isEqualTo(version);
        assertThat(first(read("src-tauri/tauri.conf.json"), "\"version\"\\s*:\\s*\"([^\"]+)\"")).as("tauri.conf.json")
                .isEqualTo(version);
        assertThat(first(read("src-tauri/Cargo.toml"), "\\[package\\].*?\\nversion\\s*=\\s*\"([^\"]+)\"")).as("Cargo.toml")
                .isEqualTo(version);
        assertThat(first(read("ui/package.json"), "\"version\"\\s*:\\s*\"([^\"]+)\"")).as("package.json")
                .isEqualTo(version);
        assertThat(first(read("ui/package-lock.json"), "\"version\"\\s*:\\s*\"([^\"]+)\"")).as("package-lock.json")
                .isEqualTo(version);
        String name = first(read("src-tauri/Cargo.toml"), "\\[package\\]\\s*name\\s*=\\s*\"([^\"]+)\"");
        assertThat(first(read("src-tauri/Cargo.lock"), "name = \"" + Pattern.quote(name) + "\"\\r?\\nversion = \"([^\"]+)\""))
                .as("Cargo.lock").isEqualTo(version);
    }

    @Test
    void theChangelogHasASectionForTheVersion() throws IOException {
        String changelog = read("CHANGELOG.md");
        String base = version().split("-")[0];
        assertThat(changelog).contains("## [" + base + "]").contains("## [Unreleased]");
        assertThat(changelog).contains("keepachangelog.com");
    }
}
