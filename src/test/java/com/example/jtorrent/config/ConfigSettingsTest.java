package com.example.jtorrent.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.util.Json;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Every setting of the settings dialog lives in Config: default, JSON, copy, example file. */
class ConfigSettingsTest {

    /** A config with every setting changed away from its default. */
    private static Config everythingChanged() {
        Config c = new Config();
        c.setPort(40000);
        c.setMaxPeers(33);
        c.setMaxGlobalPeers(77);
        c.setListenAddress("127.0.0.1");
        c.setUploadSlots(9);
        c.setMaxUploadBytesPerSec(111 * 1024);
        c.setMaxDownloadBytesPerSec(222 * 1024);
        c.setDownloadDirectory("D:\\dl\\");
        c.setStateDirectory("D:\\state");
        c.setSeedAfterComplete(false);
        c.setDhtEnabled(false);
        c.setPexEnabled(false);
        c.setLsdEnabled(false);
        c.setTransport("utp");
        c.setDhtPort(40001);
        c.setDhtBootstrapNodes(List.of("a.example:6881", "b.example:1234"));
        c.setLogLevel("DEBUG");
        c.setLogFile("D:\\logs\\x.log");
        c.setBlocklistPath("D:\\bl.txt");
        c.setPieceTimeout(21000);
        c.setRequestQueueSize(7);
        c.setConnectionTimeoutMs(2500);
        c.setUpnpEnabled(true);
        c.setAutoStart(false);
        c.setCloseToTray(false);
        c.setMaxCorruptPieces(5);
        c.setPeerTimeoutSeconds(75);
        c.setMaxActiveDownloads(2);
        c.setMaxActiveSeeds(4);
        c.setMaxActiveTorrents(6);
        c.setEncryption(com.example.jtorrent.encryption.EncryptionMode.FORCED);
        c.setStreamPort(40002);
        c.setWebPort(40003);
        c.setWebSocketPort(40004);
        return c;
    }

    @Test
    void defaultsKeepTheBehaviourTheCodeHadBeforeTheSettingsExisted() {
        Config c = new Config();

        assertThat(c.getConnectionTimeoutMs()).isEqualTo(5000);
        assertThat(c.getPieceTimeout()).isEqualTo(15000);
        assertThat(c.getRequestQueueSize()).isEqualTo(15);
        assertThat(c.isAutoStart()).isTrue();
        assertThat(c.getMaxCorruptPieces()).isEqualTo(3);
        assertThat(c.getPeerTimeoutSeconds()).isEqualTo(180);
        assertThat(c.getMaxActiveDownloads()).isEqualTo(3);
        assertThat(c.getMaxActiveSeeds()).isEqualTo(5);
        assertThat(c.getMaxActiveTorrents()).isZero();
        assertThat(c.isCloseToTray()).as("closing the window keeps the app in the tray by default").isTrue();
        assertThat(c.isSeedAfterComplete()).isTrue();
        assertThat(c.isUpnpEnabled()).isFalse();
        assertThat(c.isLsdEnabled()).as("local network discovery is on by default").isTrue();
        assertThat(c.getTransport()).isEqualTo("auto");
        assertThat(c.getStreamPort()).isEqualTo(8082);
        assertThat(c.getDhtBootstrapNodes()).contains("router.bittorrent.com:6881");
    }

    @Test
    void everySettingSurvivesAJsonRoundTrip() {
        Config original = everythingChanged();

        Config loaded = Config.fromJson(original.toJson());

        assertThat(loaded.getConnectionTimeoutMs()).isEqualTo(2500);
        assertThat(loaded.isUpnpEnabled()).isTrue();
        assertThat(loaded.isLsdEnabled()).isFalse();
        assertThat(loaded.getTransport()).isEqualTo("utp");
        assertThat(loaded.isAutoStart()).isFalse();
        assertThat(loaded.isCloseToTray()).isFalse();
        assertThat(loaded.getMaxCorruptPieces()).isEqualTo(5);
        assertThat(loaded.getPeerTimeoutSeconds()).isEqualTo(75);
        assertThat(loaded.getMaxActiveDownloads()).isEqualTo(2);
        assertThat(loaded.getMaxActiveSeeds()).isEqualTo(4);
        assertThat(loaded.getMaxActiveTorrents()).isEqualTo(6);
        assertThat(loaded.isSeedAfterComplete()).isFalse();
        assertThat(loaded.getDhtPort()).isEqualTo(40001);
        assertThat(loaded.getDhtBootstrapNodes()).containsExactly("a.example:6881", "b.example:1234");
        assertThat(loaded.getLogLevel()).isEqualTo("DEBUG");
        assertThat(loaded.getLogFile()).isEqualTo("D:\\logs\\x.log");
        assertThat(loaded.getPieceTimeout()).isEqualTo(21000);
        assertThat(loaded.getRequestQueueSize()).isEqualTo(7);
        assertThat(loaded.getStreamPort()).isEqualTo(40002);
        assertThat(loaded.getWebPort()).isEqualTo(40003);
        assertThat(loaded.getWebSocketPort()).isEqualTo(40004);
        assertThat(loaded.getMaxUploadBytesPerSec()).isEqualTo(111 * 1024);
        assertThat(loaded.getMaxDownloadBytesPerSec()).isEqualTo(222 * 1024);
        assertThat(loaded.getBlocklistPath()).isEqualTo("D:\\bl.txt");
        assertThat(loaded.toJson()).isEqualTo(original.toJson());
    }

    @Test
    void aBootstrapListOfTheWrongShapeNamesTheKey() {
        assertThatThrownBy(() -> Config.fromJson("{\"dhtBootstrapNodes\": \"a:1\"}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid configuration: \"dhtBootstrapNodes\" must be a list of text but is \"a:1\"");
        assertThatThrownBy(() -> Config.fromJson("{\"dhtBootstrapNodes\": [\"a:1\", 5]}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid configuration: \"dhtBootstrapNodes\" must be a list of text but is [\"a:1\",5]");
    }

    @Test
    void copyAndCopyFromCarryEveryField() throws Exception {
        Config original = everythingChanged();
        original.setWebPassword("pw");
        original.setTrackerBlacklist(List.of("bad.example"));
        original.setMetadataConnectTimeoutMs(1);
        original.setMetadataConnectRetries(2);
        original.setMetadataParallelPeers(3);
        original.setMetadataPieceTimeoutMs(4);

        Config copy = original.copy();
        Config target = new Config();
        target.copyFrom(original);

        for (Field field : Config.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            field.setAccessible(true);
            assertThat(field.get(copy)).as("copy() of " + field.getName()).isEqualTo(field.get(original));
            assertThat(field.get(target)).as("copyFrom() of " + field.getName()).isEqualTo(field.get(original));
        }
    }

    @Test
    void theExampleFileNamesEverySetting() throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> example = (Map<String, Object>) Json.parse(Files.readString(Paths.get("config.example.json")));
        @SuppressWarnings("unchecked")
        Map<String, Object> everything = (Map<String, Object>) Json.parse(everythingChanged().toJson());

        assertThat(example.keySet()).containsExactlyInAnyOrderElementsOf(everything.keySet());
    }

    @Test
    void theEncryptionModeIsWrittenAsAWordAndReadBack() {
        for (var mode : com.example.jtorrent.encryption.EncryptionMode.values()) {
            Config c = new Config();
            c.setEncryption(mode);

            assertThat(c.toJson()).contains("\"encryption\": \"" + mode.name().toLowerCase() + "\"");
            assertThat(Config.fromJson(c.toJson()).getEncryption()).isEqualTo(mode);
        }
    }

    @Test
    void theEncryptionModeDefaultsToDisabledAndTheOldBooleanKeyStillWorks() {
        assertThat(new Config().getEncryption()).isEqualTo(com.example.jtorrent.encryption.EncryptionMode.DISABLED);
        assertThat(Config.fromJson("{\"encryptionEnabled\": true}").getEncryption())
                .isEqualTo(com.example.jtorrent.encryption.EncryptionMode.ENABLED);
        assertThat(Config.fromJson("{\"encryptionEnabled\": false}").getEncryption())
                .isEqualTo(com.example.jtorrent.encryption.EncryptionMode.DISABLED);
        assertThat(Config.fromJson("{\"encryptionEnabled\": true, \"encryption\": \"forced\"}").getEncryption())
                .as("the new key wins").isEqualTo(com.example.jtorrent.encryption.EncryptionMode.FORCED);
    }

    @Test
    void anUnknownEncryptionModeIsRefusedWithTheValueShown() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Config.fromJson("{\"encryption\": \"maybe\"}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid configuration: \"encryption\" must be disabled, enabled or forced but is \"maybe\"");
    }
}
