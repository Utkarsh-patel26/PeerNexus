package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(10)
class RelaySettingsTest {

    @TempDir
    Path tempDir;

    private Path file(String json) throws Exception {
        return Files.writeString(tempDir.resolve("relay.json"), json);
    }

    @Test
    void withNothingGivenTheDefaultsApply() throws Exception {
        RelayConfig config = RelaySettings.build(null, Map.of(), Map.of());

        assertThat(config.tcpPort).isEqualTo(7700);
        assertThat(config.httpPort).isEqualTo(7701);
        assertThat(config.webSocketPort).as("WebSocket is off until asked for").isNegative();
        assertThat(config.trustForwardedFor).isFalse();
    }

    @Test
    void theFileSetsLimitsAndPorts() throws Exception {
        RelayConfig config = RelaySettings.build(file("{\"tcpPort\": 9000, \"nodeKbps\": 500, \"sessionMb\": 100, "
                + "\"maxSessionsPerNode\": 3, \"webSocketPort\": 8443, \"trustForwardedFor\": true, "
                + "\"idleSeconds\": 30}"), Map.of(), Map.of());

        assertThat(config.tcpPort).isEqualTo(9000);
        assertThat(config.nodeBytesPerSecond).isEqualTo(500 * 125L); // kilobits per second: 62 500 bytes
        assertThat(config.sessionByteCap).isEqualTo(100L * 1024 * 1024);
        assertThat(config.maxSessionsPerNode).isEqualTo(3);
        assertThat(config.webSocketPort).isEqualTo(8443);
        assertThat(config.trustForwardedFor).isTrue();
        assertThat(config.idleTimeoutMillis).isEqualTo(30_000);
    }

    @Test
    void turnAndLiveKitSettingsComeFromTheEnvironmentAndMustComeInSets() throws Exception {
        RelayConfig config = RelaySettings.build(null, Map.of("PEERNEXUS_RELAY_TURN_SECRET", "s",
                "PEERNEXUS_RELAY_TURN_URLS", "turn:t.example.org:3478, turns:t.example.org:5349",
                "PEERNEXUS_RELAY_TURN_TTL_SECONDS", "900", "PEERNEXUS_RELAY_LIVE_KIT_URL", "wss://sfu.example.org",
                "PEERNEXUS_RELAY_LIVE_KIT_KEY", "k", "PEERNEXUS_RELAY_LIVE_KIT_SECRET", "x".repeat(32)), Map.of());

        assertThat(config.turnUrls).containsExactly("turn:t.example.org:3478", "turns:t.example.org:5349");
        assertThat(config.turnTtlSeconds).isEqualTo(900);
        assertThat(config.liveKitUrl).isEqualTo("wss://sfu.example.org");
        assertThatThrownBy(() -> RelaySettings.build(null, Map.of("PEERNEXUS_RELAY_TURN_SECRET", "s"), Map.of()))
                .hasMessageContaining("turnSecret and turnUrls go together");
        assertThatThrownBy(() -> RelaySettings.build(null, Map.of("PEERNEXUS_RELAY_TURN_SECRET", "s",
                "PEERNEXUS_RELAY_TURN_URLS", "http://x"), Map.of())).hasMessageContaining("turn: or turns:");
        assertThatThrownBy(() -> RelaySettings.build(null, Map.of("PEERNEXUS_RELAY_LIVE_KIT_URL", "wss://s"), Map.of()))
                .hasMessageContaining("all three or none");
        assertThatThrownBy(() -> RelaySettings.build(null, Map.of("PEERNEXUS_RELAY_LIVE_KIT_URL", "wss://s",
                "PEERNEXUS_RELAY_LIVE_KIT_KEY", "k", "PEERNEXUS_RELAY_LIVE_KIT_SECRET", "short"), Map.of()))
                .hasMessageContaining("at least 32");
    }

    @Test
    void theDefaultsSuitAPersonalRelayThatStreamsVideo() throws Exception {
        RelayConfig config = RelaySettings.build(null, Map.of(), Map.of());

        assertThat(config.nodeBytesPerSecond).as("25 Mbit/s per node").isEqualTo(25_000 * 125L);
        assertThat(config.globalBytesPerSecond).as("100 Mbit/s in total").isEqualTo(100_000 * 125L);
    }

    @Test
    void theTotalStaysConfigurableAndZeroMeansUnlimited() throws Exception {
        RelayConfig config = RelaySettings.build(file("{\"globalKbps\": 8000, \"nodeKbps\": 0}"), Map.of(), Map.of());

        assertThat(config.globalBytesPerSecond).isEqualTo(8_000 * 125L);
        assertThat(config.nodeBytesPerSecond).isZero();
    }

    @Test
    void environmentVariablesOverrideTheFileAndOptionsOverrideBoth() throws Exception {
        Path json = file("{\"tcpPort\": 9000, \"httpPort\": 9001, \"udpPort\": 9002}");
        Map<String, String> env = Map.of("PEERNEXUS_RELAY_TCP_PORT", "9100", "PEERNEXUS_RELAY_HTTP_PORT", "9101");
        Map<String, String> options = Map.of("tcpPort", "9200");

        RelayConfig config = RelaySettings.build(json, env, options);

        assertThat(config.tcpPort).as("option beats env beats file").isEqualTo(9200);
        assertThat(config.httpPort).as("env beats file").isEqualTo(9101);
        assertThat(config.udpPort).as("file beats default").isEqualTo(9002);
    }

    @Test
    void theKeystoreAndItsPasswordComeFromTheEnvironmentSoTheyNeedNotLiveInAFile() throws Exception {
        RelayConfig config = RelaySettings.build(null, Map.of("PEERNEXUS_RELAY_WEB_SOCKET_PORT", "443",
                "PEERNEXUS_RELAY_TLS_KEYSTORE", "/etc/relay/relay.p12", "PEERNEXUS_RELAY_TLS_KEYSTORE_PASSWORD",
                "s3cret"), Map.of());

        assertThat(config.webSocketPort).isEqualTo(443);
        assertThat(config.tlsKeystore).isEqualTo(Path.of("/etc/relay/relay.p12"));
        assertThat(config.tlsKeystorePassword).isEqualTo("s3cret");
    }

    @Test
    void aMisspelledSettingInTheFileIsAnErrorNotSilentlyIgnored() throws Exception {
        Path json = file("{\"tcpPorts\": 9000}");

        assertThatThrownBy(() -> RelaySettings.build(json, Map.of(), Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tcpPorts");
    }

    @Test
    void aValueThatIsNotANumberNamesTheSettingAndWhereItCameFrom() throws Exception {
        assertThatThrownBy(() -> RelaySettings.build(null, Map.of("PEERNEXUS_RELAY_TCP_PORT", "lots"), Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tcpPort")
                .hasMessageContaining("PEERNEXUS_RELAY_TCP_PORT");
        assertThatThrownBy(() -> RelaySettings.build(null, Map.of(), Map.of("tcpPort", "70000")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tcpPort");
        assertThatThrownBy(() -> RelaySettings.build(null, Map.of(), Map.of("maxSessionsPerNode", "-1")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxSessionsPerNode");
    }

    @Test
    void aFileThatIsNotJsonIsRefusedWithTheFileName() throws Exception {
        Path json = file("not json");

        assertThatThrownBy(() -> RelaySettings.build(json, Map.of(), Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("relay.json");
    }
}
