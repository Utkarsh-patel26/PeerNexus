package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The image build runs in the repository as its context: a file the Dockerfile copies must not be in .dockerignore. */
class DockerContextGuardTest {

    private static List<String> copiedFromContext() throws IOException {
        List<String> sources = new ArrayList<>();
        for (String line : Files.readAllLines(Paths.get("docker", "Dockerfile"), StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("COPY ") || trimmed.contains("--from=")) {
                continue;
            }
            String[] words = trimmed.substring(5).trim().split("\\s+");
            for (int i = 0; i < words.length - 1; i++) {
                if (!words[i].startsWith("--")) {
                    sources.add(words[i]);
                }
            }
        }
        return sources;
    }

    /** Whether .dockerignore leaves the path out of the context: the last matching rule wins, "!" puts it back. */
    static boolean ignored(List<String> rules, String path) {
        boolean ignored = false;
        for (String rule : rules) {
            String text = rule.trim();
            if (text.isEmpty() || text.startsWith("#")) {
                continue;
            }
            boolean negate = text.startsWith("!");
            String pattern = negate ? text.substring(1) : text;
            if (pattern.endsWith("/")) {
                pattern = pattern.substring(0, pattern.length() - 1);
            }
            if (matches(pattern, path)) {
                ignored = !negate;
            }
        }
        return ignored;
    }

    private static boolean matches(String pattern, String path) {
        if (pattern.equals(path) || path.startsWith(pattern + "/")) {
            return true;
        }
        String regex = pattern.replace(".", "\\.").replace("*", "[^/]*");
        return path.matches(regex) || path.matches(regex + "/.*");
    }

    @Test
    void everyFileTheDockerfileCopiesIsInTheBuildContext() throws IOException {
        List<String> rules = Files.readAllLines(Path.of(".dockerignore"), StandardCharsets.UTF_8);

        List<String> left = new ArrayList<>();
        for (String source : copiedFromContext()) {
            if (ignored(rules, source)) {
                left.add(source);
            }
        }

        assertThat(copiedFromContext()).as("the Dockerfile copies something from the context").isNotEmpty();
        assertThat(left).as("copied by the Dockerfile but excluded by .dockerignore").isEmpty();
    }

    @Test
    void theRuleMatcherFollowsDockerignoreSemantics() {
        List<String> rules = List.of("docker/", "*.md", "!docker/peernexus", "target/");

        assertThat(ignored(rules, "docker/peernexus")).isFalse();
        assertThat(ignored(rules, "docker/Dockerfile")).isTrue();
        assertThat(ignored(rules, "README.md")).isTrue();
        assertThat(ignored(rules, "pom.xml")).isFalse();
        assertThat(ignored(rules, "target/x.jar")).isTrue();
    }
}
