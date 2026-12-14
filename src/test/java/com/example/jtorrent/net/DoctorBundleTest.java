package com.example.jtorrent.net;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DoctorBundleTest {

    @TempDir
    Path tempDir;

    private static Map<String, String> read(Path zip) throws IOException {
        Map<String, String> entries = new HashMap<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (ZipEntry entry : java.util.Collections.list(file.entries())) {
                entries.put(entry.getName(), new String(file.getInputStream(entry).readAllBytes(),
                        StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    @Test
    void theBundleHoldsTheCheckTheSystemTheSettingsAndTheLogTailWithEverythingPrivateRemoved() throws Exception {
        NetworkReport report = NetworkClassifier.classify(new NetworkClassifier.Facts(List.of(), 6881,
                List.of(new NetworkClassifier.Observation("relay.example.org:7700",
                        new java.net.InetSocketAddress("203.0.113.77", 6881))), java.util.Optional.empty(),
                java.util.Optional.empty(), "https://user:pw@relay.example.org", true, 40));
        Config config = new Config();
        config.setWebPassword("hunter2-secret");
        config.setStateDirectory(tempDir.resolve("state").toString());
        Path log = tempDir.resolve("app.log");
        Files.writeString(log, "line one\nget peernexus://s/ABCDEFGHIJKLMNOPQRSTUVWXYZ?k=KEYKEYKEY\nlast line\n");
        Path target = tempDir.resolve("out").resolve("report.zip");

        DoctorBundle.write(target, report, config, log, tempDir.toString());

        Map<String, String> entries = read(target);
        assertThat(entries).containsKeys("README.txt", "doctor.txt", "doctor.json", "system.txt", "config.json",
                "log-tail.txt");
        String everything = String.join("\n", entries.values());
        assertThat(everything).doesNotContain("hunter2-secret").doesNotContain("KEYKEYKEY").doesNotContain("pw@")
                .doesNotContain("203.0.113.77").doesNotContain(tempDir.toString());
        assertThat(entries.get("doctor.txt")).contains("203.0.113.x");
        assertThat(entries.get("log-tail.txt")).contains("line one").contains("last line")
                .contains("<share link removed>");
        assertThat(entries.get("config.json")).doesNotContain("webPassword").doesNotContain("stateDirectory");
        assertThat(entries.get("system.txt")).contains("PeerNexus ").contains("Java: ");
    }

    @Test
    void withoutALogFileTheBundleSaysSoInsteadOfFailing() throws Exception {
        NetworkReport report = NetworkClassifier.classify(new NetworkClassifier.Facts(List.of(), 6881, List.of(),
                java.util.Optional.empty(), java.util.Optional.empty(), null, false, -1));
        Path target = tempDir.resolve("report.zip");

        DoctorBundle.write(target, report, new Config(), null, "");

        assertThat(read(target).get("log-tail.txt")).contains("no log file");
    }

    @Test
    void onlyTheLastFourHundredLogLinesAreKept() throws Exception {
        NetworkReport report = NetworkClassifier.classify(new NetworkClassifier.Facts(List.of(), 6881, List.of(),
                java.util.Optional.empty(), java.util.Optional.empty(), null, false, -1));
        Path log = tempDir.resolve("big.log");
        Files.write(log, java.util.stream.IntStream.range(0, 1000).mapToObj(i -> "entry " + i).toList());
        Path target = tempDir.resolve("report.zip");

        DoctorBundle.write(target, report, new Config(), log, "");

        String tail = read(target).get("log-tail.txt");
        assertThat(tail).contains("entry 999").contains("entry 600").doesNotContain("entry 599\n");
    }
}
