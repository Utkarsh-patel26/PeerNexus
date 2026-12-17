package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Every setting the engine keeps can be changed in the Settings screen, or is listed in
 * {@code config-internal.json} with the reason it is not. A new setting that is neither fails here.
 */
@Timeout(30)
class ConfigCoverageTest {

    private static Set<String> keys() {
        Config config = new Config();
        config.setLogFile("peernexus.log"); // the settings that are left out while they are empty
        config.setBlocklistPath("list.txt");
        return new TreeSet<>(JsonResponse.parse(config.toJson()).keySet());
    }

    private static Map<String, Object> internal() throws IOException {
        try (InputStream in = ConfigCoverageTest.class.getResourceAsStream("/config-internal.json")) {
            assertThat(in).as("config-internal.json").isNotNull();
            return new TreeMap<>(JsonResponse.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        }
    }

    private static String settingsScreen() throws IOException {
        return Files.readString(Path.of("ui/src/screens/Settings.svelte"), StandardCharsets.UTF_8);
    }

    private static boolean editable(String screen, String key) {
        return screen.contains("'" + key + "'") || screen.contains("form." + key);
    }

    @Test
    void everySettingIsEditableInTheSettingsScreenOrListedAsInternalWithAReason() throws IOException {
        String screen = settingsScreen();
        Map<String, Object> internal = internal();
        Set<String> uncovered = new TreeSet<>();
        for (String key : keys()) {
            if (!editable(screen, key) && !internal.containsKey(key)) {
                uncovered.add(key);
            }
        }
        assertThat(uncovered).as("settings that the Settings screen cannot change and that are not listed as internal").isEmpty();
    }

    @Test
    void theInternalListHoldsOnlyRealSettingsThatTheScreenDoesNotEditAndEachHasAReason() throws IOException {
        String screen = settingsScreen();
        Set<String> keys = keys();
        for (Map.Entry<String, Object> entry : internal().entrySet()) {
            assertThat(keys).as("%s is a setting", entry.getKey()).contains(entry.getKey());
            assertThat(editable(screen, entry.getKey())).as("%s is edited in Settings, so it is not internal", entry.getKey())
                    .isFalse();
            assertThat(String.valueOf(entry.getValue()).length()).as("reason for %s", entry.getKey()).isGreaterThan(15);
        }
    }
}
