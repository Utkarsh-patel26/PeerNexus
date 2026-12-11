package com.example.jtorrent.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** An exception nobody caught leaves a diagnostic dump behind. */
class CrashHandlerTest {

    @TempDir
    Path tempDir;

    private Thread.UncaughtExceptionHandler before;

    @BeforeEach
    void remember() {
        before = Thread.getDefaultUncaughtExceptionHandler();
    }

    @AfterEach
    void restore() {
        Thread.setDefaultUncaughtExceptionHandler(before);
    }

    @Test
    @Timeout(30)
    void anUncaughtExceptionInAnyThreadWritesACrashDumpNamingTheThreadAndTheError() throws Exception {
        DiagnosticDump.installCrashHandler(tempDir);
        Thread thread = new Thread(() -> {
            throw new IllegalStateException("kaboom-detail");
        }, "doomed-thread");

        thread.start();
        thread.join();

        List<Path> dumps;
        try (Stream<Path> files = Files.list(tempDir)) {
            dumps = files.toList();
        }
        assertThat(dumps).hasSize(1);
        assertThat(dumps.get(0).getFileName().toString()).startsWith("diagnostic-dump_crash_");
        assertThat(Files.readString(dumps.get(0))).contains("doomed-thread").contains("IllegalStateException")
                .contains("kaboom-detail");
    }
}
