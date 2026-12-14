package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The project's logger fills in %s and %d, not {}: a {} in a log call is printed as it is and hides the value. */
class LogPlaceholderGuardTest {

    @Test
    void noLogCallUsesBracePlaceholders() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(Path.of("src", "main", "java"))) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (line.matches(".*\\blogger\\.(debug|info|warn|error)\\(\".*\\{}.*")) {
                        found.add(file + ":" + (i + 1));
                    }
                }
            }
        }
        assertThat(found).as("log calls with {} placeholders").isEmpty();
    }
}
