package com.example.jtorrent.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class UriSchemeRegistrarTest {

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    @Test
    void theValuesNameTheSchemeTheLauncherAndPassTheLinkAsOneQuotedArgument() {
        List<UriSchemeRegistrar.Entry> entries = UriSchemeRegistrar.entries("peernexus",
                "C:\\Users\\me\\AppData\\Local\\PeerNexus\\PeerNexus.exe");

        assertThat(entries).containsExactly(
                new UriSchemeRegistrar.Entry("Software\\Classes\\peernexus", null, "URL:PeerNexus share link"),
                new UriSchemeRegistrar.Entry("Software\\Classes\\peernexus", "URL Protocol", ""),
                new UriSchemeRegistrar.Entry("Software\\Classes\\peernexus\\DefaultIcon", null,
                        "\"C:\\Users\\me\\AppData\\Local\\PeerNexus\\PeerNexus.exe\",0"),
                new UriSchemeRegistrar.Entry("Software\\Classes\\peernexus\\shell\\open\\command", null,
                        "\"C:\\Users\\me\\AppData\\Local\\PeerNexus\\PeerNexus.exe\" get \"%1\""));
    }

    @Test
    void nothingIsWrittenOffWindowsOrWithoutALauncher() throws Exception {
        List<UriSchemeRegistrar.Entry> written = new ArrayList<>();

        assertThat(UriSchemeRegistrar.register("peernexus", "/opt/x", written::add, false))
                .isEqualTo(UriSchemeRegistrar.Result.UNSUPPORTED);
        assertThat(UriSchemeRegistrar.register("peernexus", null, written::add, true))
                .isEqualTo(UriSchemeRegistrar.Result.NO_LAUNCHER);
        assertThat(UriSchemeRegistrar.register("peernexus", " ", written::add, true))
                .isEqualTo(UriSchemeRegistrar.Result.NO_LAUNCHER);
        assertThat(written).isEmpty();
    }

    @Test
    void aSchemeThatIsNoSchemeIsRefusedBeforeAnythingIsWritten() {
        List<UriSchemeRegistrar.Entry> written = new ArrayList<>();

        assertThatThrownBy(() -> UriSchemeRegistrar.register("a\\b", "C:\\x.exe", written::add, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(written).isEmpty();
    }

    private static String reg(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("reg"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        return output;
    }

    @Test
    void onWindowsTheKeysReallyAppearInTheCurrentUsersRegistryAndGoAgain() throws Exception {
        if (!WINDOWS) {
            assertThat(UriSchemeRegistrar.register("peernexus", "/x", entry -> { }, false))
                    .as("off Windows nothing is registered this way").isEqualTo(UriSchemeRegistrar.Result.UNSUPPORTED);
            return;
        }
        String scheme = "pnxtest" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String launcher = "C:\\Program Files\\PeerNexus Test\\PeerNexus.exe";
        try {
            UriSchemeRegistrar.Result result = UriSchemeRegistrar.register(scheme, launcher,
                    UriSchemeRegistrar.regExe(), true);

            assertThat(result).isEqualTo(UriSchemeRegistrar.Result.REGISTERED);
            String root = reg("query", "HKCU\\Software\\Classes\\" + scheme);
            assertThat(root).contains("URL:PeerNexus share link").contains("URL Protocol");
            String command = reg("query", "HKCU\\Software\\Classes\\" + scheme + "\\shell\\open\\command", "/ve");
            assertThat(command).contains("\"" + launcher + "\" get \"%1\"");
            String icon = reg("query", "HKCU\\Software\\Classes\\" + scheme + "\\DefaultIcon", "/ve");
            assertThat(icon).contains("\"" + launcher + "\",0");
            assertThat(UriSchemeRegistrar.register(scheme, launcher, UriSchemeRegistrar.regExe(), true))
                    .as("registering again is harmless").isEqualTo(UriSchemeRegistrar.Result.REGISTERED);
        } finally {
            reg("delete", "HKCU\\Software\\Classes\\" + scheme, "/f");
        }
        assertThat(reg("query", "HKCU\\Software\\Classes\\" + scheme)).as("the test left nothing behind")
                .doesNotContain("URL Protocol");
    }

    @Test
    void aFailingRegistryIsReportedNotSwallowed() {
        UriSchemeRegistrar.Registry broken = entry -> {
            throw new IOException("access denied");
        };

        assertThatThrownBy(() -> UriSchemeRegistrar.register("peernexus", "C:\\x.exe", broken, true))
                .isInstanceOf(IOException.class).hasMessageContaining("access denied");
    }
}
