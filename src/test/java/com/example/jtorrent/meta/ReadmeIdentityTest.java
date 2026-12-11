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
        String prefix = FormatUtils.peerIdPrefix(BuildInfo.version());

        assertThat(readme()).contains("`" + prefix + "`").contains("`" + BuildInfo.version() + "`");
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
