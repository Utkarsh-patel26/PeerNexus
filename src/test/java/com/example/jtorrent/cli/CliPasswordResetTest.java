package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.web.WebCredentials;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code peernexus password reset}: a new random web password, shown once, kept only as a hash. */
@Timeout(60)
class CliPasswordResetTest {

    @TempDir
    Path dir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final Cli cli = new Cli(new PrintStream(outBytes, true, StandardCharsets.UTF_8),
            new PrintStream(errBytes, true, StandardCharsets.UTF_8), args -> { });

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String shownPassword() {
        return out().lines().map(String::strip).filter(line -> line.matches("[A-Za-z0-9]{24}")).findFirst().orElse("");
    }

    @Test
    void printsANewPasswordOnceAndStoresOnlyItsHash() throws Exception {
        Path file = dir.resolve("config.json");
        Files.writeString(file, "{\"maxPeers\": 77}");

        int code = cli.run(new String[] {"password", "reset", "--config", file.toString()});

        assertThat(code).as(errBytes.toString(StandardCharsets.UTF_8)).isZero();
        String password = shownPassword();
        assertThat(password).hasSize(24);
        String saved = Files.readString(file);
        assertThat(saved).doesNotContain(password).contains("\"maxPeers\": 77").contains("pbkdf2-sha256$");
        assertThat(WebCredentials.verify(password, Config.fromFile(file).getWebPasswordHash())).isTrue();
    }

    @Test
    void replacesTheOldPasswordSoTheOldOneNoLongerWorks() throws Exception {
        Path file = dir.resolve("config.json");
        Files.writeString(file, "{\"webPasswordHash\": \"" + WebCredentials.hash("the old one") + "\"}");

        assertThat(cli.run(new String[] {"password", "reset", "--config", file.toString()})).isZero();

        String stored = Config.fromFile(file).getWebPasswordHash();
        assertThat(WebCredentials.verify("the old one", stored)).isFalse();
        assertThat(WebCredentials.verify(shownPassword(), stored)).isTrue();
    }

    @Test
    void worksWhenThereIsNoSettingsFileYet() throws Exception {
        Path file = dir.resolve("new").resolve("config.json");

        assertThat(cli.run(new String[] {"password", "reset", "--config", file.toString()})).isZero();

        assertThat(Files.exists(file)).isTrue();
    }

    @Test
    void anUnreadableSettingsFileIsAnErrorAndIsLeftAlone() throws Exception {
        Path file = dir.resolve("config.json");
        Files.writeString(file, "{ not json");

        int code = cli.run(new String[] {"password", "reset", "--config", file.toString()});

        assertThat(code).isEqualTo(1);
        assertThat(Files.readString(file)).isEqualTo("{ not json");
        assertThat(out()).doesNotContain("pbkdf2");
    }

    @Test
    void itNeedsTheWordReset() {
        assertThat(cli.run(new String[] {"password"})).isEqualTo(2);
        assertThat(cli.run(new String[] {"password", "show"})).isEqualTo(2);
    }

    @Test
    void usageNamesIt() {
        assertThat(Cli.usage()).contains("password reset");
    }
}
