package com.example.jtorrent.meta;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Clicking a peernexus:// link must open PeerNexus on every desktop: the registration for each one is shipped. */
class UriSchemeRegistrationTest {

    private static String read(String file) throws Exception {
        return Files.readString(Path.of("packaging", file));
    }

    @Test
    void windowsRegistersTheSchemeForTheCurrentUserAndPassesTheLinkAsOneArgument() throws Exception {
        String reg = read("windows/peernexus-uri-scheme.reg");

        assertThat(reg).contains("[HKEY_CURRENT_USER\\Software\\Classes\\peernexus]")
                .contains("\"URL Protocol\"=\"\"")
                .contains("[HKEY_CURRENT_USER\\Software\\Classes\\peernexus\\shell\\open\\command]")
                .contains("get \\\"%1\\\"");
    }

    @Test
    void linuxDeclaresTheSchemeHandlerInTheDesktopFile() throws Exception {
        String desktop = read("linux/peernexus.desktop");

        assertThat(desktop).contains("[Desktop Entry]").contains("MimeType=x-scheme-handler/peernexus;")
                .containsPattern("Exec=.*peernexus.* get %u");
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<String, Object> tauriConfig() throws Exception {
        return (java.util.Map<String, Object>) com.example.jtorrent.util.Json.parse(
                Files.readString(Path.of("src-tauri", "tauri.conf.json")));
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<String, Object> map(Object value) {
        return (java.util.Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static java.util.List<Object> list(Object value) {
        return (java.util.List<Object>) value;
    }

    @Test
    void theDesktopAppDeclaresThePeernexusAndMagnetSchemesAndTorrentFilesForEverySystem() throws Exception {
        java.util.Map<String, Object> config = tauriConfig();

        Object schemes = map(map(map(config.get("plugins")).get("deep-link")).get("desktop")).get("schemes");
        assertThat(list(schemes)).containsExactlyInAnyOrder("peernexus", "magnet");
        java.util.Map<String, Object> association = map(list(map(config.get("bundle")).get("fileAssociations")).get(0));
        assertThat(list(association.get("ext"))).containsExactly("torrent");
        assertThat(association.get("mimeType")).isEqualTo("application/x-bittorrent");
    }

    @Test
    void theInstallersCarryTheEngineTheInterfaceAndTheToolsAndBuildEveryFormat() throws Exception {
        java.util.Map<String, Object> bundle = map(tauriConfig().get("bundle"));

        assertThat(bundle.get("active")).isEqualTo(Boolean.TRUE);
        assertThat(list(bundle.get("targets"))).contains("nsis", "msi", "dmg", "deb", "rpm", "appimage");
        assertThat(list(bundle.get("externalBin"))).containsExactly("binaries/peernexus");
        assertThat(map(bundle.get("resources"))).containsKeys("tools", "../ui/dist");
        assertThat(Files.readString(Path.of(".github", "workflows", "installers.yml")))
                .contains("fetch-tools.sh", "tauri", "installer-");
    }

    @Test
    void theReadmeInPackagingSaysHowEachOneIsInstalled() throws Exception {
        String readme = read("README.md");

        assertThat(readme).contains("reg import").contains("update-desktop-database").contains("Tauri");
    }
}
