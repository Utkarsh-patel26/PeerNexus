package com.example.jtorrent.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.cli.Cli;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayServer;
import com.example.jtorrent.support.TorrentFixture;
import com.example.jtorrent.util.Json;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code doctor} against a real relay on loopback: the relay answers, the report says what it saw. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CliDoctorIntegrationTest {

    @TempDir
    Path tempDir;

    private String run(String relayList, String... extra) throws Exception {
        Path config = tempDir.resolve("config.json");
        Files.writeString(config, "{\"port\": " + TorrentFixture.freePort() + ", \"dhtEnabled\": false, "
                + "\"upnpEnabled\": false, \"relays\": [" + relayList + "], \"stateDirectory\": \""
                + tempDir.resolve("state").toString().replace("\\", "\\\\") + "\"}", StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Cli cli = new Cli(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), args -> { }, args -> { });
        java.util.List<String> args = new java.util.ArrayList<>(java.util.List.of("doctor", "--config",
                config.toString()));
        args.addAll(java.util.List.of(extra));

        assertThat(cli.run(args.toArray(new String[0]))).isZero();
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    @SuppressWarnings("unchecked")
    void withARelayOnLoopbackTheReportSaysNoNatAndTheRelayIsReachable() throws Exception {
        int port = TorrentFixture.freePort();
        try (RelayServer relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(port, port, 0)
                .ipRates(0, 0))) {
            relay.start();

            Map<String, Object> json = (Map<String, Object>) Json.parse(run("\"tcp://127.0.0.1:" + port + "\"",
                    "--json"));

            assertThat(json).as("one relay, address not on an interface").containsEntry("nat", "UNDETERMINED");
            assertThat((Map<String, Object>) json.get("relay")).containsEntry("reachable", true);
            assertThat(json).containsEntry("outcome", "DIRECT_LIKELY");
            assertThat((java.util.List<Object>) json.get("publicAddresses")).hasSize(1);
        }
    }

    @Test
    void withoutARelayTheTextSaysSoAndWhatToDoAboutIt() throws Exception {
        String text = run("");

        assertThat(text).contains("Relay:           none configured").contains("Expected: ")
                .contains("\"relays\"");
    }
}
