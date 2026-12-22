package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class InstanceHandoffTest {

    @TempDir
    Path state;

    private static final String LINK = com.example.jtorrent.share.ShareLink.of(filled(20, 1), filled(32, 100),
            List.of(), List.of("203.0.113.5:6881"), "a.bin", 10L, null).toPeerNexusUri();

    private static byte[] filled(int length, int start) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (start + i);
        }
        return bytes;
    }

    @Test
    void failedCallbackDoesNotAcknowledgeOrDisableTheListener() throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        try (InstanceHandoff running = InstanceHandoff.listen(state, link -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("private-handler-marker");
            }
        })) {
            assertThat(InstanceHandoff.forward(state, LINK)).isFalse();
            assertThat(InstanceHandoff.forward(state, LINK)).isTrue();
            assertThat(attempts.get()).isEqualTo(2);
        }
    }

    @Test
    void aSecondStartHandsItsLinkToTheRunningApplicationOverLoopback() throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        try (InstanceHandoff running = InstanceHandoff.listen(state, received::add)) {
            assertThat(InstanceHandoff.forward(state, LINK)).isTrue();
            assertThat(InstanceHandoff.forward(state, "magnet:?xt=urn:btih:abc")).isTrue();
            await().atMost(Duration.ofSeconds(10)).until(() -> received.size() == 2);
            assertThat(received).containsExactly(LINK, "magnet:?xt=urn:btih:abc");
        }
    }

    @Test
    void previousInstanceClosingDoesNotRemoveTheNewListener() throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        try (var previous = InstanceHandoff.listen(state, ignored -> { });
             var current = InstanceHandoff.listen(state, received::add)) {
            previous.close();
            assertThat(InstanceHandoff.forward(state, LINK)).isTrue();
            assertThat(received).containsExactly(LINK);
        }
        assertThat(Files.exists(state.resolve(InstanceHandoff.FILE))).isFalse();
    }

    @Test
    void withNoRunningApplicationOrAfterItClosedForwardingReportsFalse() throws Exception {
        assertThat(InstanceHandoff.forward(state, LINK)).isFalse();
        List<String> received = new CopyOnWriteArrayList<>();
        InstanceHandoff running = InstanceHandoff.listen(state, received::add);
        running.close();

        assertThat(InstanceHandoff.forward(state, LINK)).isFalse();
        assertThat(Files.exists(state.resolve(InstanceHandoff.FILE))).isFalse();
        assertThat(received).isEmpty();
    }

    @Test
    void aStaleLockFileWhoseApplicationIsGoneIsNotTrusted() throws Exception {
        Files.writeString(state.resolve(InstanceHandoff.FILE), "1\nabcdef\n");

        assertThat(InstanceHandoff.forward(state, LINK)).isFalse();
    }

    @Test
    void aCallerWithoutTheTokenOrWithSomethingThatIsNotALinkIsRefused() throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        try (InstanceHandoff running = InstanceHandoff.listen(state, received::add)) {
            int port = Integer.parseInt(Files.readAllLines(state.resolve(InstanceHandoff.FILE)).get(0));
            String token = Files.readAllLines(state.resolve(InstanceHandoff.FILE)).get(1);

            assertThat(send(port, "wrongtoken " + LINK)).isEqualTo("no");
            assertThat(send(port, LINK)).isEqualTo("no");
            assertThat(send(port, token + " calc.exe")).isEqualTo("no");
            assertThat(send(port, token + " file:///etc/passwd")).isEqualTo("no");
            assertThat(send(port, token + " " + "x".repeat(20_000))).isEqualTo("no");
            assertThat(received).isEmpty();
            assertThat(send(port, token + " " + LINK)).isEqualTo("ok");
            await().atMost(Duration.ofSeconds(10)).until(() -> received.size() == 1);
        }
    }

    @Test
    void theArgumentsOfAnOperatingSystemStartAreRecognised() {
        assertThat(InstanceHandoff.linkOf(List.of(LINK))).isEqualTo(LINK);
        assertThat(InstanceHandoff.linkOf(List.of("get", LINK))).isEqualTo(LINK);
        assertThat(InstanceHandoff.linkOf(List.of("magnet:?xt=urn:btih:abc"))).isNotNull();
        assertThat(InstanceHandoff.linkOf(List.of("C:\\Users\\a\\x.torrent"))).isNotNull();
        assertThat(InstanceHandoff.linkOf(List.of())).isNull();
        assertThat(InstanceHandoff.linkOf(List.of("get", LINK, "out"))).isNull();
        assertThat(InstanceHandoff.linkOf(List.of("share", LINK))).isNull();
        assertThat(InstanceHandoff.linkOf(List.of("--version"))).isNull();
        assertThat(InstanceHandoff.isOpenable("https://example.org/page")).isFalse();
    }

    private static String send(int port, String line) throws Exception {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return new String(socket.getInputStream().readNBytes(3), StandardCharsets.US_ASCII).strip();
        }
    }
}
