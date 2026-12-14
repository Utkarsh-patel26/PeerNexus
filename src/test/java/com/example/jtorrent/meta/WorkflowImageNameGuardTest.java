package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Docker refuses an image name with upper-case letters, and a GitHub user or repository name may have them. */
class WorkflowImageNameGuardTest {

    @Test
    void everyWorkflowThatTakesTheImageNameFromTheRepositoryLowerCasesIt() throws Exception {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of(".github", "workflows"))) {
            for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".yml"))::iterator) {
                String text = Files.readString(file);
                boolean usesRepositoryName = text.contains("IMAGE_NAME: ${{ github.repository }}");
                boolean lowerCases = text.contains("tr '[:upper:]' '[:lower:]'") || text.contains(",,}");
                if (usesRepositoryName && !lowerCases) {
                    offenders.add(file.getFileName().toString());
                }
            }
        }
        assertThat(offenders).as("workflows that use the repository name as an image name without lower-casing it")
                .isEmpty();
    }
}
