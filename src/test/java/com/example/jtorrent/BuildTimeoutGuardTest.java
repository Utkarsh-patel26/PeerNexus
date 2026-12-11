package com.example.jtorrent;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** A hung test run must fail with a clear message instead of hanging the build for hours. */
class BuildTimeoutGuardTest {

    private static String plugin(String pom, String artifactId) {
        Matcher m = Pattern.compile("<plugin>(?:(?!</plugin>).)*?<artifactId>" + artifactId
                + "</artifactId>.*?</plugin>", Pattern.DOTALL).matcher(pom);
        assertThat(m.find()).as(artifactId + " is configured").isTrue();
        return m.group();
    }

    @Test
    void surefireAndFailsafeKillAForkedRunAfterThirtyMinutes() throws Exception {
        String pom = Files.readString(Path.of("pom.xml"));
        for (String id : new String[] {"maven-surefire-plugin", "maven-failsafe-plugin"}) {
            assertThat(plugin(pom, id)).as(id)
                    .containsPattern("<forkedProcessTimeoutInSeconds>1800</forkedProcessTimeoutInSeconds>");
        }
    }
}
