package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.PerformanceMetrics;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The diagnostic dump: what it contains, and that the web password never gets in. */
class DiagnosticReportTest {

    @TempDir
    Path tempDir;

    private static final Map<String, String> PROPS = Map.of("os.name", "TestOS", "os.version", "9.9", "os.arch", "x99",
            "java.version", "99", "java.vendor", "Nobody", "java.home", "/jvm");

    private Config config() {
        Config config = new Config();
        config.setWebPassword("hunter2-secret");
        config.setPort(51234);
        config.setLogLevel("DEBUG");
        return config;
    }

    @Test
    void theDumpHasSystemConfigurationMetricsAndTheRecentLogAndHidesThePassword() throws Exception {
        Path log = tempDir.resolve("app.log");
        Files.writeString(log, "2026-12-11 10:00:00.000 [INFO ] [core] first line\n"
                + "2026-12-11 10:00:01.000 [WARN ] [peer] last line about hunter2-secret\n");
        try (PerformanceMetrics metrics = new PerformanceMetrics(0)) {
            metrics.incrementCounter(PerformanceMetrics.BYTES_DOWNLOADED, 12345);

            String text = DiagnosticReport.render("user-requested", null, config(), metrics, log, PROPS::get);

            assertThat(text).contains("JTorrent Diagnostic Dump").contains("Reason: user-requested")
                    .contains("OS: TestOS 9.9").contains("Java Version: 99")
                    .contains("\"port\": 51234").contains("\"logLevel\": \"DEBUG\"")
                    .contains("webPassword: ***")
                    .contains("bytes.downloaded").contains("12345")
                    .contains("first line").contains("last line about")
                    .contains("Torrents: none running");
            assertThat(text).as("the password is hidden everywhere, also where a log line repeats it")
                    .doesNotContain("hunter2-secret");
        }
    }

    @Test
    void anUnsetPasswordAndAMissingLogFileAreReportedNotHidden() throws Exception {
        Config config = config();
        config.setWebPassword("");
        try (PerformanceMetrics metrics = new PerformanceMetrics(0)) {
            String text = DiagnosticReport.render("x", null, config, metrics, tempDir.resolve("none.log"), PROPS::get);

            assertThat(text).contains("webPassword: (not set)").contains("Recent log: (no log file)");
        }
    }

    @Test
    void writeCreatesTheDumpFileInTheDirectory() throws Exception {
        try (PerformanceMetrics metrics = new PerformanceMetrics(0)) {
            Path file = DiagnosticReport.write(tempDir.resolve("dumps"), "cli", null, config(), metrics, null);

            assertThat(file).exists().hasParent(tempDir.resolve("dumps"));
            assertThat(file.getFileName().toString()).startsWith("diagnostic-dump_cli_");
            assertThat(Files.readString(file)).contains("JTorrent Diagnostic Dump").doesNotContain("hunter2-secret");
        }
    }

    @Test
    void gaugesFollowTheRunningSessions() throws Exception {
        try (PerformanceMetrics metrics = new PerformanceMetrics(0)) {
            DiagnosticReport.refreshGauges(null, metrics);

            assertThat(metrics.getGauge(PerformanceMetrics.ACTIVE_TORRENTS)).isZero();
            assertThat(metrics.getGauge(PerformanceMetrics.ACTIVE_PEERS)).isZero();
        }
    }
}
