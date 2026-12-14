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

    private static org.w3c.dom.Document plist() throws Exception {
        javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        return factory.newDocumentBuilder().parse(Path.of("packaging", "macos/Info.plist").toFile());
    }

    @Test
    void macosDeclaresTheSchemeInTheBundleInfoAsAWellFormedPlist() throws Exception {
        org.w3c.dom.Document document = plist();
        org.w3c.dom.NodeList keys = document.getElementsByTagName("key");
        int urlTypes = -1;
        for (int i = 0; i < keys.getLength(); i++) {
            if (keys.item(i).getTextContent().equals("CFBundleURLTypes")) {
                urlTypes = i;
            }
        }
        assertThat(urlTypes).as("CFBundleURLTypes is in the plist").isGreaterThanOrEqualTo(0);
        org.w3c.dom.Node array = keys.item(urlTypes).getNextSibling();
        while (array != null && !(array instanceof org.w3c.dom.Element)) {
            array = array.getNextSibling();
        }
        assertThat(array.getNodeName()).isEqualTo("array");
        assertThat(array.getTextContent()).contains("CFBundleURLSchemes").contains("peernexus")
                .contains("PeerNexus share link");
        assertThat(document.getDocumentElement().getNodeName()).isEqualTo("plist");
    }

    @Test
    void theMacosPlistKeepsEveryWordJpackageReplacesAndTheBuildUsesIt() throws Exception {
        String plist = read("macos/Info.plist");

        assertThat(plist).contains("DEPLOY_LAUNCHER_NAME", "DEPLOY_BUNDLE_IDENTIFIER", "DEPLOY_BUNDLE_NAME",
                "DEPLOY_BUNDLE_SHORT_VERSION", "DEPLOY_BUNDLE_CFBUNDLE_VERSION", "DEPLOY_ICON_FILE");
        assertThat(read("build-installer.sh")).contains("macos/Info.plist").contains("--resource-dir");
    }

    @Test
    void theReadmeInPackagingSaysHowEachOneIsInstalled() throws Exception {
        String readme = read("README.md");

        assertThat(readme).contains("reg import").contains("update-desktop-database").contains("jpackage");
    }
}
