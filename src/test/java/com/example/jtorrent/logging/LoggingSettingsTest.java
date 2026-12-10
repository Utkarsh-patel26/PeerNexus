package com.example.jtorrent.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.config.Config;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The log level and log file of the settings dialog decide what the logger writes and where. */
class LoggingSettingsTest {

    @TempDir
    Path tempDir;

    private Logger.LogLevel levelBefore;
    private Path fileBefore;

    @BeforeEach
    void remember() {
        levelBefore = Logger.getGlobalLevel();
        fileBefore = Logger.getLogFile();
    }

    @AfterEach
    void restore() {
        Logger.setGlobalLevel(levelBefore);
        Logger.setLogFile(fileBefore);
    }

    private static Config config(String level, Path file) {
        Config config = new Config();
        config.setLogLevel(level);
        config.setLogFile(file == null ? null : file.toString());
        return config;
    }

    @Test
    void theLevelFiltersWhatReachesTheFile() throws Exception {
        Path file = tempDir.resolve("logs").resolve("app.log");
        Logger logger = Logger.getLogger("LoggingSettingsTest");

        LoggingSettings.apply(config("ERROR", file));
        logger.info("quiet-info-line");
        logger.error("loud-error-line");
        LoggingSettings.apply(config("DEBUG", file));
        logger.debug("detailed-debug-line");

        String text = Files.readString(file);
        assertThat(text).contains("loud-error-line").contains("detailed-debug-line").doesNotContain("quiet-info-line");
    }

    @Test
    void theLogFileIsCreatedWithItsDirectoryAndCanBeSwitchedOff() throws Exception {
        Path file = tempDir.resolve("a").resolve("b").resolve("c.log");

        LoggingSettings.apply(config("INFO", file));
        assertThat(Logger.getLogFile()).isEqualTo(file);
        assertThat(file.getParent()).isDirectory();

        LoggingSettings.apply(config("INFO", null));
        assertThat(Logger.getLogFile()).isNull();
    }

    @Test
    void anUnknownLevelIsAnErrorNotSilentlyInfo() {
        assertThatThrownBy(() -> LoggingSettings.apply(config("LOUD", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown log level \"LOUD\"; use TRACE, DEBUG, INFO, WARN or ERROR");
        assertThat(Logger.getGlobalLevel()).as("unchanged").isEqualTo(levelBefore);
    }

    @Test
    void levelNamesAreCaseInsensitive() {
        LoggingSettings.apply(config("warn", null));

        assertThat(Logger.getGlobalLevel()).isEqualTo(Logger.LogLevel.WARN);
    }
}
