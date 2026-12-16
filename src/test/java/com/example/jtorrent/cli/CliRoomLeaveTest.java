package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code peernexus room leave}: asks the running program to leave a room, with the web password. */
@Timeout(60)
class CliRoomLeaveTest {

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final Cli cli = new Cli(new PrintStream(outBytes, true, StandardCharsets.UTF_8),
            new PrintStream(errBytes, true, StandardCharsets.UTF_8), args -> { });
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private int daemon(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath() + " "
                    + exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return server.getAddress().getPort();
    }

    private Path config(int port) throws IOException {
        Path file = tempDir.resolve("config.json");
        Files.writeString(file, "{\"webPort\": " + port + ", \"stateDirectory\": \""
                + tempDir.resolve("state").toString().replace("\\", "\\\\") + "\"}");
        return file;
    }

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void leavesTheRoomOfTheRunningProgramWithThePassword() throws Exception {
        int port = daemon(200, "{\"success\":true,\"data\":{\"left\":true}}");

        int code = cli.run(new String[] {"room", "leave", "abc234", "--config", config(port).toString(),
                "--password", "s3cret"});

        assertThat(code).as(err()).isZero();
        assertThat(out()).contains("Left the room");
        String basic = "Basic " + Base64.getEncoder().encodeToString("admin:s3cret".getBytes(StandardCharsets.UTF_8));
        assertThat(requests).containsExactly("DELETE /api/rooms/abc234 " + basic);
    }

    @Test
    void aRoomThatIsNotJoinedIsAnErrorThatSaysSo() throws Exception {
        int port = daemon(404, "{\"success\":false,\"error\":\"You are not in that room\"}");

        int code = cli.run(new String[] {"room", "leave", "abc234", "--config", config(port).toString(),
                "--password", "pw"});

        assertThat(code).isEqualTo(1);
        assertThat(err()).contains("You are not in that room");
    }

    @Test
    void aWrongPasswordIsExplained() throws Exception {
        int port = daemon(401, "");

        int code = cli.run(new String[] {"room", "leave", "abc234", "--config", config(port).toString(),
                "--password", "wrong"});

        assertThat(code).isEqualTo(1);
        assertThat(err()).contains("password");
    }

    @Test
    void whenNothingIsRunningItSaysSoInsteadOfFailingWithAStackTrace() throws Exception {
        int port;
        try (java.net.ServerSocket free = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = free.getLocalPort();
        }

        int code = cli.run(new String[] {"room", "leave", "abc234", "--config", config(port).toString(),
                "--password", "pw"});

        assertThat(code).isEqualTo(1);
        assertThat(err()).contains("No running PeerNexus answered on port " + port);
    }

    @Test
    void itNeedsTheRoomToLeave() {
        assertThat(cli.run(new String[] {"room", "leave"})).isNotZero();
        assertThat(err()).contains("room leave <link|id>");
    }

    @Test
    void thePasswordMayComeFromTheEnvironmentVariableInstead() {
        assertThat(Cli.usage()).contains("room leave <link|id>").contains("PEERNEXUS_PASSWORD");
    }
}
