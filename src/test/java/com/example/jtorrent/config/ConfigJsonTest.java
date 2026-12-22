package com.example.jtorrent.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The config file goes through the one JSON implementation: strict, exact errors, and every shipped file round-trips. */
class ConfigJsonTest {

    @TempDir
    Path tempDir;

    private static void assertRejects(String json, String message) {
        assertThatThrownBy(() -> Config.fromJson(json)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    @Test
    void malformedJsonIsAnErrorNamingTheKeyOrPositionNeverDefaults() {
        assertRejects("{\"maxPeers\": ",
                "Invalid configuration: Invalid JSON at line 1, column 14 (at $.maxPeers): expected a value but found end of input");
        assertRejects("", "Invalid configuration: Invalid JSON at line 1, column 1 (at $): expected a value but found end of input");
        assertRejects("{\"port\": 1,}",
                "Invalid configuration: Invalid JSON at line 1, column 12 (at $): expected a key but found '}'");
        assertRejects("[1]", "Invalid configuration: the top level must be a JSON object");
    }

    @Test
    void aValueOfTheWrongTypeNamesTheKey() {
        assertRejects("{\"maxPeers\": \"many\"}", "Invalid configuration: \"maxPeers\" must be a whole number but is \"many\"");
        assertRejects("{\"port\": 1.5}", "Invalid configuration: \"port\" must be a whole number but is 1.5");
        assertRejects("{\"dhtEnabled\": 1}", "Invalid configuration: \"dhtEnabled\" must be true or false but is 1");
        assertRejects("{\"logLevel\": 5}", "Invalid configuration: \"logLevel\" must be text but is 5");
        assertRejects("{\"downloadDirectory\": null}", "Invalid configuration: \"downloadDirectory\" must be text but is null");
        assertRejects("{\"port\": 99999999999}", "Invalid configuration: \"port\" is out of range: 99999999999");
    }

    @Test
    void aLegacyUnescapedWindowsPathIsRejectedAtTheBadEscape() {
        assertRejects("{\"downloadDirectory\": \"C:\\data\"}",
                "Invalid configuration: Invalid JSON at line 1, column 26 (at $.downloadDirectory): invalid escape '\\d'");
    }

    @Test
    void aPathEndingInABackslashSurvivesAtripThroughTheFile() throws Exception {
        Config config = new Config();
        config.setDownloadDirectory("D:\\Downloads\\");
        config.setBlocklistPath("C:\\lists\\with \"quotes\", and commas\\");

        Path file = tempDir.resolve("config.json");
        new ConfigStore(file).save(config);
        Config loaded = new ConfigStore(file).load();

        assertThat(loaded.getDownloadDirectory()).isEqualTo("D:\\Downloads\\");
        assertThat(loaded.getBlocklistPath()).isEqualTo("C:\\lists\\with \"quotes\", and commas\\");
    }

    @Test
    void unknownKeysAreIgnoredAndUnicodeEscapesAreDecoded() throws Exception {
        Config config = Config.fromFile(Paths.get("src/test/resources/configs/unicode-and-unknown-keys.json"));

        assertThat(config.getDownloadDirectory()).isEqualTo("/home/us\u00e9r/T\u00f6rrents");
        assertThat(config.getPort()).isEqualTo(6881);
    }

    @Test
    void theFullFileLoadsEveryKeyItNames() throws Exception {
        Config config = Config.fromFile(Paths.get("src/test/resources/configs/full.json"));

        assertThat(config.getPort()).isEqualTo(51413);
        assertThat(config.getMaxPeers()).isEqualTo(80);
        assertThat(config.getMaxGlobalPeers()).isEqualTo(300);
        assertThat(config.getListenAddress()).isEqualTo("127.0.0.1");
        assertThat(config.getUploadSlots()).isEqualTo(6);
        assertThat(config.getMaxUploadBytesPerSec()).isEqualTo(512 * 1024);
        assertThat(config.getMaxDownloadBytesPerSec()).isEqualTo(4096 * 1024);
        assertThat(config.getDownloadDirectory()).isEqualTo("D:\\Downloads\\torrents\\");
        assertThat(config.isSeedAfterComplete()).isFalse();
        assertThat(config.isDhtEnabled()).isFalse();
        assertThat(config.getLogLevel()).isEqualTo("DEBUG");
        assertThat(config.getBlocklistPath()).isEqualTo("C:\\lists\\p2p, \"best\".txt");
        assertThat(config.getMetadataPieceTimeoutMs()).isEqualTo(7000);
    }

    @Test
    void everyConfigFileWeShipRoundTripsExactly() throws IOException {
        try (Stream<Path> files = Stream.concat(Files.list(Paths.get("src/test/resources/configs")),
                Stream.of(Paths.get("config.example.json")))) {
            for (Path file : files.toList()) {
                Config first = Config.fromFile(file);
                String written = first.toJson();
                Config second = Config.fromJson(written);

                assertThat(second.toJson()).as(file.toString()).isEqualTo(written);
                assertThat(Json.parse(written)).as("output is valid JSON: " + file).isInstanceOf(java.util.Map.class);
            }
        }
    }

    @Test
    void theSavedFileIsPrettyPrintedUtf8() throws Exception {
        Config config = new Config();
        config.setDownloadDirectory("/home/us\u00e9r");
        Path file = tempDir.resolve("c.json");

        new ConfigStore(file).save(config);

        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertThat(text).startsWith("{\n  \"port\": ").contains("us\u00e9r");
    }

    @Test
    void aFailedReplacePreservesTheTargetAndCleansUpItsTemporaryFile() throws Exception {
        Path blocked = Files.createDirectory(tempDir.resolve("config.json"));
        Path existing = Files.writeString(blocked.resolve("keep.txt"), "existing contents");

        assertThatThrownBy(() -> new ConfigStore(blocked).save(new Config())).isInstanceOf(IOException.class);

        assertThat(Files.readString(existing)).isEqualTo("existing contents");
        try (Stream<Path> files = Files.list(tempDir)) {
            assertThat(files.toList()).containsExactly(blocked);
        }
    }
}
