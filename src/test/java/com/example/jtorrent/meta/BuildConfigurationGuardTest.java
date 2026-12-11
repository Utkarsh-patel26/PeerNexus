package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The build must not be able to pass by running nothing: no flag that skips tests or tolerates "no tests", no hidden
 * excludes, every Maven test step followed by the report check, and every integration or stress class picked up by
 * the plugin that is meant to run it.
 */
class BuildConfigurationGuardTest {

    private static final Path WORKFLOWS = Path.of(".github", "workflows");
    private static final Path SCRIPTS = Path.of(".github", "scripts");
    private static final Path TEST_ROOT = Path.of("src", "test", "java");

    private static final List<Pattern> SKIP_FLAGS = List.of(
            Pattern.compile("-DskipTests"),
            Pattern.compile("-Dmaven[.]test[.]skip"),
            Pattern.compile("-DskipITs"),
            Pattern.compile("-Dskip[A-Za-z]*Tests?"),
            Pattern.compile("failIfNoTests[ ]*=[ ]*false"),
            Pattern.compile("failIfNoSpecifiedTests[ ]*=[ ]*false"),
            Pattern.compile("-Dtest[.]integration"),
            Pattern.compile("<skipTests>[ ]*true"),
            Pattern.compile("<skip>[ ]*true"),
            Pattern.compile("testFailureIgnore"));

    private static List<Path> buildFiles() throws IOException {
        List<Path> files = new ArrayList<>();
        files.add(Path.of("pom.xml"));
        for (Path dir : List.of(WORKFLOWS, SCRIPTS)) {
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.filter(Files::isRegularFile).forEach(files::add);
            }
        }
        return files;
    }

    @Test
    void noBuildFileSkipsTestsOrToleratesAnEmptyRun() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : buildFiles()) {
            String text = Files.readString(file);
            for (Pattern flag : SKIP_FLAGS) {
                Matcher matcher = flag.matcher(text);
                while (matcher.find()) {
                    int line = 1 + (int) text.substring(0, matcher.start()).chars().filter(c -> c == '\n').count();
                    violations.add(file + ":" + line + " -> " + matcher.group());
                }
            }
        }
        assertThat(violations).as("flags that let a build pass without running tests").isEmpty();
    }

    @Test
    void theOnlyExcludesInThePomAreTheTwoThatHandTheIntegrationAndStressClassesToFailsafe() throws IOException {
        String pom = Files.readString(Path.of("pom.xml"));
        List<String> excludes = new ArrayList<>();
        for (String plugin : List.of("maven-surefire-plugin", "maven-failsafe-plugin")) {
            int start = pom.indexOf("<artifactId>" + plugin + "</artifactId>");
            String block = pom.substring(start, pom.indexOf("</plugin>", start));
            Matcher matcher = Pattern.compile("<exclude>([^<]*)</exclude>").matcher(block);
            while (matcher.find()) {
                excludes.add(matcher.group(1).trim());
            }
        }
        assertThat(excludes).as("test excludes of surefire and failsafe")
                .containsExactlyInAnyOrder("**/*IntegrationTest.java", "**/*StressTest.java");
        assertThat(pom).as("failsafe takes what surefire leaves").contains("<include>${it.includes}</include>");
    }

    @Test
    void everyClassUnderIntegrationAndStressIsNamedSoThatFailsafeRunsIt() throws IOException {
        List<String> misnamed = new ArrayList<>();
        for (String folder : List.of("integration", "stress")) {
            Path dir = TEST_ROOT.resolve(Path.of("com", "example", "jtorrent", folder));
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : walk.filter(p -> p.toString().endsWith("Test.java")).toList()) {
                    String name = file.getFileName().toString();
                    boolean fine = folder.equals("integration") ? name.endsWith("IntegrationTest.java")
                            : name.endsWith("StressTest.java");
                    if (!fine) {
                        misnamed.add(file.toString());
                    }
                }
            }
        }
        assertThat(misnamed).as("classes that neither surefire nor failsafe would run").isEmpty();
    }

    @Test
    void everyMavenStepThatRunsTestsIsFollowedByTheReportCheck() throws IOException {
        Pattern runsTests = Pattern.compile("mvn[^\n]*[ ](test|verify|package|failsafe:integration-test)([ ]|\n|$)");
        List<String> unchecked = new ArrayList<>();
        try (Stream<Path> walk = Files.list(WORKFLOWS)) {
            for (Path workflow : walk.filter(p -> p.toString().endsWith(".yml")).toList()) {
                String[] steps = Files.readString(workflow).split("(?m)^[ ]+- name:");
                for (int i = 1; i < steps.length; i++) {
                    if (runsTests.matcher(steps[i]).find() && !steps[i].contains("check-test-reports.sh")
                            && !(i + 1 < steps.length && steps[i + 1].contains("check-test-reports.sh"))) {
                        unchecked.add(workflow.getFileName() + ": " + steps[i].lines().findFirst().orElse("").trim());
                    }
                }
            }
        }
        assertThat(unchecked).as("test steps whose reports are not checked for skips").isEmpty();
    }

    @Test
    void theReportCheckReadsBothSurefireAndFailsafeReports() throws IOException {
        String script = Files.readString(SCRIPTS.resolve("check-test-reports.sh"));

        assertThat(script).contains("surefire-reports").contains("failsafe-reports");
    }
}
