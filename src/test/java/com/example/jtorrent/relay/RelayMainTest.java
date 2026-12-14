package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.cli.Cli;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RelayMainTest {

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private RelayServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    void theRelayStartsFromAFileAndOptionsAndAnswersItsHealthCheck() throws Exception {
        Path file = Files.writeString(tempDir.resolve("relay.json"), "{\"maxSessionsPerNode\": 4}");

        server = RelayMain.start(List.of("--config", file.toString(), "--bind", "127.0.0.1", "--tcp-port", "0",
                "--udp-port", "0", "--http-port", "0"), Map.of(), out);

        HttpResponse<String> health = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.httpPort() + "/healthz")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(health.statusCode()).isEqualTo(200);
        String report = outBytes.toString(StandardCharsets.UTF_8);
        assertThat(report).contains("relay started").contains("tcp=" + server.tcpPort())
                .contains("http=" + server.httpPort());
    }

    @Test
    void theStartReportNeverContainsAKeystorePassword() throws Exception {
        Path missing = tempDir.resolve("nothing.p12");

        assertThatThrownBy(() -> RelayMain.start(List.of("--bind", "127.0.0.1", "--tcp-port", "0", "--udp-port",
                "0", "--http-port", "0", "--ws-port", "0", "--tls-keystore", missing.toString()),
                Map.of("PEERNEXUS_RELAY_TLS_KEYSTORE_PASSWORD", "hunter2-secret"), out))
                .isInstanceOf(java.io.IOException.class);

        assertThat(outBytes.toString(StandardCharsets.UTF_8)).doesNotContain("hunter2-secret");
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).doesNotContain("hunter2-secret");
    }

    @Test
    void aWrongOptionValueIsReportedByNameAndNothingStarts() {
        assertThatThrownBy(() -> RelayMain.start(List.of("--tcp-port", "99999"), Map.of(), out))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tcpPort");
    }

    @Test
    void thePeernexusCommandKnowsTheRelayCommandAndItsOptions() {
        List<List<String>> launched = new ArrayList<>();
        Cli cli = new Cli(out, err, a -> { }, a -> { }).withRelay(launched::add);

        assertThat(cli.check(new String[] {"relay", "--bogus"})).isPresent();
        assertThat(cli.check(new String[] {"relay", "--tcp-port", "99999"})).isPresent();
        assertThat(cli.check(new String[] {"relay", "--config", "r.json", "--ws-port", "443"})).isEmpty();
        assertThat(cli.run(new String[] {"relay", "--tcp-port", "7800"})).isZero();

        assertThat(launched).containsExactly(List.of("--tcp-port", "7800"));
        assertThat(Cli.usage()).contains("relay [options]").contains("PEERNEXUS_RELAY_");
    }
}
