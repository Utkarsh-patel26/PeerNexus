package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Source scan that keeps skipped / vacuous tests out of the repository.
 */
class NoSkippedTestsGuardTest {

    private static final Path TEST_ROOT = Paths.get("src", "test", "java");
    private static final Path SELF = TEST_ROOT.resolve(
            Paths.get("com", "example", "jtorrent", "meta", "NoSkippedTestsGuardTest.java"));

    private static final List<Pattern> BANNED = List.of(
            Pattern.compile("@Disabled\\b"),
            Pattern.compile("@Ignore\\b"),
            Pattern.compile("@(Enabled|Disabled)(If|On\\w*|For\\w*|IfSystemProperty|IfEnvironmentVariable)\\b"),
            Pattern.compile("@Tag\\s*\\("),
            Pattern.compile("\\bAssumptions\\b"),
            Pattern.compile("\\bassume(True|False|That|ThatNoException|NotNull)\\s*\\("),
            Pattern.compile("\\bassumingThat\\s*\\("),
            Pattern.compile("assertTrue\\s*\\(\\s*true\\s*\\)"),
            Pattern.compile("assertThat\\s*\\(\\s*true\\s*\\)\\s*\\.isTrue"),
            Pattern.compile("GraphicsEnvironment\\s*\\.\\s*isHeadless"),
            Pattern.compile("catch\\s*\\([^)]*\\)\\s*\\{\\s*\\}"),
            Pattern.compile("Thread\\s*\\.\\s*sleep\\s*\\("));

    @Test
    void noTestUsesSkipAnnotationsAssumptionsOrSilentCatches() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : javaTestFiles()) {
            if (file.equals(SELF)) {
                continue;
            }
            String src = Files.readString(file);
            for (Pattern p : BANNED) {
                var m = p.matcher(src);
                while (m.find()) {
                    int line = 1 + (int) src.substring(0, m.start()).chars().filter(c -> c == '\n').count();
                    violations.add(file + ":" + line + " -> " + p.pattern());
                }
            }
        }
        assertThat(violations).as("banned skip/vacuous-test patterns").isEmpty();
    }

    @Test
    void everyTestMethodContainsAnAssertion() throws IOException {
        Pattern testMethod = Pattern.compile(
                "@(?:Test|ParameterizedTest|RepeatedTest)\\b(.*?)(?=@(?:Test|ParameterizedTest|RepeatedTest)\\b|\\z)",
                Pattern.DOTALL);
        Pattern assertion = Pattern.compile(
                "\\b(assert\\w*|fail|verify\\w*|assertThat\\w*|assertThrows\\w*|await\\w*|when\\s*\\(\\s*\\w+)\\s*\\(|"
                        + "\\.(is\\w+|has\\w+|contains\\w*|isEqualTo|await\\w*|until)\\s*\\(|"
                        + "assertThat|verify|expectThrows|\\.get\\s*\\(\\s*\\d+\\s*,|\\.await\\s*\\(");
        List<String> assertionFree = new ArrayList<>();
        for (Path file : javaTestFiles()) {
            if (file.equals(SELF)) {
                continue;
            }
            String src = Files.readString(file);
            var m = testMethod.matcher(src);
            while (m.find()) {
                if (!assertion.matcher(m.group(1)).find()) {
                    int line = 1 + (int) src.substring(0, m.start()).chars().filter(c -> c == '\n').count();
                    assertionFree.add(file + ":" + line);
                }
            }
        }
        assertThat(assertionFree).as("test methods with no assertion").isEmpty();
    }

    private static List<Path> javaTestFiles() throws IOException {
        try (Stream<Path> s = Files.walk(TEST_ROOT)) {
            return s.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }
}
