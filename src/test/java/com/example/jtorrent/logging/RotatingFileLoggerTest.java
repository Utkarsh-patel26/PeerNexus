package com.example.jtorrent.logging;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The project logger's file sink: size rotation, a bounded number of files, level and file from the config. */
class RotatingFileLoggerTest {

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

    private long filesNextTo(Path log) throws Exception {
        try (Stream<Path> files = Files.list(log.getParent())) {
            return files.filter(p -> p.getFileName().toString().startsWith(log.getFileName().toString())).count();
        }
    }

    private Config config(Path file, int kb, int backups) {
        Config config = new Config();
        config.setLogLevel("INFO");
        config.setLogFile(file.toString());
        config.setLogMaxFileKB(kb);
        config.setLogBackupCount(backups);
        return config;
    }

    @Test
    void aFileThatAnotherProgramHoldsOpenDuringRotationDoesNotStopTheLogging() throws Exception {
        Path log = tempDir.resolve("held.log");
        LoggingSettings.apply(config(log, 1, 2));
        Logger logger = Logger.getLogger("Held");
        String filler = "y".repeat(200);
        logger.info("first %s", filler);

        // an indexer or virus scanner opening the file: on Windows it cannot be renamed while open
        try (var holder = new java.io.FileInputStream(log.toFile())) {
            for (int i = 0; i < 10; i++) {
                logger.info("while-held-%02d %s", i, filler);
            }
        }
        for (int i = 0; i < 10; i++) {
            logger.info("after-%02d %s", i, filler);
        }

        String everything = Files.readString(log) + (Files.exists(log.resolveSibling("held.log.1"))
                ? Files.readString(log.resolveSibling("held.log.1")) : "");
        assertThat(everything).as("logging went on after the file was released").contains("after-09");
        assertThat(log.resolveSibling("held.log.1")).as("the rotation happened once it could").exists();
        assertThat(Files.size(log)).as("the live file is back near the limit").isLessThan(1024 + 400);
    }

    @Test
    void theLoggerRotatesTheFileAtTheConfiguredSizeAndKeepsOnlyTheConfiguredNumberOfFiles() throws Exception {
        Path log = tempDir.resolve("app.log");
        LoggingSettings.apply(config(log, 1, 2));
        Logger logger = Logger.getLogger("Rotation");
        String filler = "x".repeat(200);

        for (int i = 0; i < 40; i++) {
            logger.info("entry-%03d %s", i, filler);
        }

        assertThat(filesNextTo(log)).as("current file plus 2 backups").isEqualTo(3);
        assertThat(log.resolveSibling("app.log.1")).exists();
        assertThat(log.resolveSibling("app.log.2")).exists();
        assertThat(log.resolveSibling("app.log.3")).doesNotExist();
        assertThat(Files.size(log)).as("the live file stays near the limit").isLessThan(1024 + 400);
        assertThat(Files.readString(log) + Files.readString(log.resolveSibling("app.log.1"))).as("newest entries are in the newest files").contains("entry-039");
        assertThat(Files.readString(log.resolveSibling("app.log.2"))).doesNotContain("entry-000");
    }

    @Test
    void sizeIsCountedInBytesNotCharacters() throws Exception {
        Path log = tempDir.resolve("utf.log");
        LoggingSettings.apply(config(log, 1, 1));
        Logger logger = Logger.getLogger("Utf");

        for (int i = 0; i < 10; i++) {
            logger.info("é".repeat(100));
        }

        assertThat(log.resolveSibling("utf.log.1")).as("10 lines of 200+ bytes exceed 1 KB").exists();
    }

    @Test
    void lowerLevelsNeverReachTheFileAndChangingTheLevelTakesEffectAtOnce() throws Exception {
        Path log = tempDir.resolve("level.log");
        Config config = config(log, 100, 3);
        config.setLogLevel("WARN");
        LoggingSettings.apply(config);
        Logger logger = Logger.getLogger("Levels");

        logger.info("info-hidden");
        logger.warn("warn-shown");
        config.setLogLevel("DEBUG");
        LoggingSettings.apply(config);
        logger.debug("debug-shown");

        assertThat(Files.readString(log)).contains("warn-shown", "debug-shown").doesNotContain("info-hidden");
    }

    @Test
    void anExceptionStackTraceFollowsItsEntryInTheFile() throws Exception {
        Path log = tempDir.resolve("trace.log");
        LoggingSettings.apply(config(log, 100, 3));

        Logger.getLogger("Trace").error("it failed", new IllegalStateException("boom-detail"));

        assertThat(Files.readString(log)).contains("it failed").contains("IllegalStateException: boom-detail");
    }
}
