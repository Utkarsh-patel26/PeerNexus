package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The README only claims what the program does: the cut features must not come back as claims. */
class ReadmeScopeTest {

    private static final Pattern CUT_FEATURES = Pattern.compile(
            "(?<![A-Za-z])(?:RSS|proxy|proxies|SOCKS[45]?|plug-?ins?)(?![A-Za-z])|torrent search|search integration"
                    + "|automation rule|rule-based|rule engine|bandwidth schedul|super[- ]?seed|stalled download"
                    + "|batch operations?|torrent labels?|label manager",
            Pattern.CASE_INSENSITIVE);

    @Test
    void theReadmeDoesNotMentionRssSearchPluginsProxyAutomationSchedulesOrSuperSeeding() throws IOException {
        String readme = Files.readString(Paths.get("README.md"), StandardCharsets.UTF_8);

        var matcher = CUT_FEATURES.matcher(readme);
        StringBuilder found = new StringBuilder();
        while (matcher.find()) {
            int line = (int) readme.substring(0, matcher.start()).chars().filter(c -> c == '\n').count() + 1;
            found.append("line ").append(line).append(": ").append(matcher.group()).append('\n');
        }

        assertThat(found.toString()).as("README mentions of cut features").isEmpty();
    }
}
