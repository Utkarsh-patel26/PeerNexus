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

    @Test
    void macosDeclaresTheSchemeInTheBundleInfo() throws Exception {
        String plist = read("macos/Info.plist.url-types.xml");

        assertThat(plist).contains("<key>CFBundleURLTypes</key>").contains("<string>peernexus</string>")
                .contains("<key>CFBundleURLSchemes</key>");
    }

    @Test
    void theReadmeInPackagingSaysHowEachOneIsInstalled() throws Exception {
        String readme = read("README.md");

        assertThat(readme).contains("reg import").contains("update-desktop-database").contains("jpackage");
    }
}
