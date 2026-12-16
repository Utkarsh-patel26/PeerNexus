package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The web password: none by default, a random one made at the first start, and only its hash on disk. */
class WebCredentialsTest {

    @TempDir
    Path dir;

    private static String basic(String password) {
        return "Basic " + Base64.getEncoder().encodeToString(("admin:" + password).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aNewConfigHasNoPasswordAndNoDefaultOne() {
        Config config = new Config();

        assertThat(config.getWebPassword()).isNull();
        assertThat(config.getWebPasswordHash()).isEmpty();
    }

    @Test
    void theFirstStartMakesAStrongPasswordSavesOnlyItsHashAndReturnsTheTextOnce() throws IOException {
        Config config = new Config();
        ConfigStore store = new ConfigStore(dir.resolve("config.json"));

        WebCredentials.Outcome first = WebCredentials.prepare(config, store, true);

        assertThat(first.generated()).hasSizeGreaterThanOrEqualTo(20);
        String saved = Files.readString(dir.resolve("config.json"));
        assertThat(saved).doesNotContain(first.generated()).contains("webPasswordHash").contains("pbkdf2-sha256$");
        AuthManager auth = first.auth();
        assertThat(auth.authenticate(basic(first.generated()))).isTrue();
        assertThat(auth.authenticate(basic("admin"))).isFalse();
        assertThat(auth.authenticate(null)).isFalse();
    }

    @Test
    void twoFirstStartsMakeDifferentPasswords() throws IOException {
        String a = WebCredentials.prepare(new Config(), new ConfigStore(dir.resolve("a.json")), false).generated();
        String b = WebCredentials.prepare(new Config(), new ConfigStore(dir.resolve("b.json")), false).generated();

        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void thePasswordIsKeptAcrossStartsAndNotShownAgain() throws IOException {
        ConfigStore store = new ConfigStore(dir.resolve("config.json"));
        String password = WebCredentials.prepare(new Config(), store, true).generated();

        WebCredentials.Outcome second = WebCredentials.prepare(store.load(), store, true);

        assertThat(second.generated()).isNull();
        assertThat(second.auth().authenticate(basic(password))).isTrue();
        assertThat(second.auth().authenticate(basic(password + "x"))).isFalse();
    }

    @Test
    void aPasswordGivenOnTheCommandLineIsUsedForThatRunAndNeverSaved() throws IOException {
        Config config = new Config();
        config.setWebPassword("my own phrase");
        Path file = dir.resolve("config.json");

        WebCredentials.Outcome outcome = WebCredentials.prepare(config, new ConfigStore(file), true);

        assertThat(outcome.generated()).isNull();
        assertThat(outcome.auth().authenticate(basic("my own phrase"))).isTrue();
        assertThat(Files.exists(file) ? Files.readString(file) : "").doesNotContain("my own phrase");
    }

    @Test
    void anOldPlainPasswordInTheFileIsReplacedByItsHash() throws IOException {
        Path file = dir.resolve("config.json");
        Files.writeString(file, "{\"webPassword\": \"old secret\"}");
        ConfigStore store = new ConfigStore(file);

        WebCredentials.Outcome outcome = WebCredentials.prepare(store.load(), store, true);

        assertThat(outcome.generated()).isNull();
        assertThat(outcome.auth().authenticate(basic("old secret"))).isTrue();
        assertThat(Files.readString(file)).doesNotContain("old secret").contains("pbkdf2-sha256$");
    }

    @Test
    void theOldDefaultAdminIsNotAPassword() throws IOException {
        Path file = dir.resolve("config.json");
        Files.writeString(file, "{\"webPassword\": \"admin\"}");
        ConfigStore store = new ConfigStore(file);

        WebCredentials.Outcome outcome = WebCredentials.prepare(store.load(), store, true);

        assertThat(outcome.generated()).isNotNull();
        assertThat(outcome.auth().authenticate(basic("admin"))).isFalse();
    }

    @Test
    void anEmptyPasswordIsRefusedWhenOtherComputersCanReachTheServer() {
        Config config = new Config();
        config.setWebPassword("");

        assertThatThrownBy(() -> WebCredentials.prepare(config, new ConfigStore(dir.resolve("c.json")), true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without a password")
                .hasMessageContaining("--bind 127.0.0.1");
    }

    @Test
    void anEmptyPasswordIsAllowedWhenOnlyThisComputerCanReachTheServer() throws IOException {
        Config config = new Config();
        config.setWebPassword("");

        WebCredentials.Outcome outcome = WebCredentials.prepare(config, new ConfigStore(dir.resolve("c.json")), false);

        assertThat(outcome.generated()).isNull();
        assertThat(outcome.auth().authenticate(null)).isTrue();
    }

    @Test
    void hashesAreSaltedAndCheckedInFull() {
        String a = WebCredentials.hash("same");
        String b = WebCredentials.hash("same");

        assertThat(a).isNotEqualTo(b);
        assertThat(WebCredentials.verify("same", a)).isTrue();
        assertThat(WebCredentials.verify("same ", a)).isFalse();
        assertThat(WebCredentials.verify("same", "not a hash")).isFalse();
        assertThat(WebCredentials.verify(null, a)).isFalse();
    }

    @Test
    void aProgramThatStartsTheServerCanGiveThePasswordInTheEnvironmentInsteadOfTheCommandLine() {
        Config config = new Config();

        WebCredentials.applyEnvironment(config, name -> name.equals("PEERNEXUS_PASSWORD") ? "from the shell" : null);

        assertThat(config.getWebPassword()).isEqualTo("from the shell");
        assertThat(config.isWebPasswordFromFile()).isFalse();
    }

    @Test
    void theCommandLineWinsOverTheEnvironmentAndAnEmptyVariableIsIgnored() {
        Config given = new Config();
        given.setWebPassword("typed");
        WebCredentials.applyEnvironment(given, name -> "from the environment");
        Config empty = new Config();
        WebCredentials.applyEnvironment(empty, name -> "");

        assertThat(given.getWebPassword()).isEqualTo("typed");
        assertThat(empty.getWebPassword()).isNull();
    }

    @Test
    void onlyTheLoopbackAddressesAreOnlyThisComputer() {
        assertThat(WebCredentials.reachableFromElsewhere(null)).isTrue();
        assertThat(WebCredentials.reachableFromElsewhere("0.0.0.0")).isTrue();
        assertThat(WebCredentials.reachableFromElsewhere("192.168.1.5")).isTrue();
        assertThat(WebCredentials.reachableFromElsewhere("127.0.0.1")).isFalse();
        assertThat(WebCredentials.reachableFromElsewhere("localhost")).isFalse();
        assertThat(WebCredentials.reachableFromElsewhere("::1")).isFalse();
    }
}
