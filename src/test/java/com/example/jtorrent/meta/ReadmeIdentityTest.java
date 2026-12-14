package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.util.BuildInfo;
import com.example.jtorrent.util.FormatUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** What the README says about the program's identity and default ports is what the program does. */
class ReadmeIdentityTest {

    private static String readme() throws Exception {
        return Files.readString(Path.of("README.md"));
    }

    @Test
    void theClientIdAndVersionInTheReadmeAreTheOnesTheBuildProduces() throws Exception {
        // the README names the version of the source tree; a release build carries the tag's version instead (the
        // installer workflows set it before they build), so only a build of the tree itself must equal the README
        java.util.regex.Matcher stated = java.util.regex.Pattern.compile("\\(version `([^`]+)`").matcher(readme());
        assertThat(stated.find()).as("the README says which version it describes").isTrue();
        String prefix = FormatUtils.peerIdPrefix(stated.group(1));
        assertThat(readme()).as("the README's peer id prefix follows its version").contains("`" + prefix + "`");
        if (BuildInfo.version().endsWith("-SNAPSHOT")) {
            assertThat(BuildInfo.version()).isEqualTo(stated.group(1));
        } else {
            assertThat(FormatUtils.peerIdPrefix(BuildInfo.version())).startsWith("-PN");
        }
    }

    @Test
    void theDefaultStreamPortInTheReadmeIsTheConfiguredDefault() throws Exception {
        assertThat(readme()).contains("default **" + new Config().getStreamPort() + "**");
        assertThat(readme()).contains("| `" + new Config().getStreamPort() + "` | TCP |");
    }

    @Test
    void thePeerIdPrefixFollowsTheVersionNumbers() {
        assertThat(FormatUtils.peerIdPrefix("1.0.0-SNAPSHOT")).isEqualTo("-PN1000-");
        assertThat(FormatUtils.peerIdPrefix("2.13.4")).as("a number above 9 is capped at 9").isEqualTo("-PN2940-");
        assertThat(FormatUtils.peerIdPrefix("unknown")).isEqualTo("-PN0000-");
    }
}
