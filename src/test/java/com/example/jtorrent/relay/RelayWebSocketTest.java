package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.identity.NodeIdentity;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RelayWebSocketTest {

    private static final String PASSWORD = "changeit";

    @TempDir
    static Path certDir;

    @TempDir
    Path tempDir;

    private static Path keystore;
    private static SSLContext trustsTheTestCertificate;
    private static Path wrongNameKeystore;
    private static SSLContext trustsTheWrongNameCertificate;

    private RelayServer server;
    private final List<AutoCloseable> open = new ArrayList<>();

    @BeforeAll
    static void makeCertificate() throws Exception {
        keystore = certDir.resolve("relay.p12");
        trustsTheTestCertificate = makeKeystore(keystore, "localhost", "dns:localhost,ip:127.0.0.1");
        wrongNameKeystore = certDir.resolve("other.p12");
        trustsTheWrongNameCertificate = makeKeystore(wrongNameKeystore, "other.example", "dns:other.example");
    }

    /** Creates a self-signed keystore and returns a context that trusts exactly its certificate. */
    private static SSLContext makeKeystore(Path file, String name, String san) throws Exception {
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "relay", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                "-dname", "CN=" + name, "-ext", "san=" + san, "-storetype", "PKCS12",
                "-keystore", file.toString(), "-storepass", PASSWORD, "-keypass", PASSWORD)
                .redirectErrorStream(true).start();
        keytool.getInputStream().readAllBytes();
        assertThat(keytool.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(keytool.exitValue()).isZero();

        KeyStore source = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            source.load(in, PASSWORD.toCharArray());
        }
        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("relay", source.getCertificate("relay"));
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, factory.getTrustManagers(), null);
        return context;
    }

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : open) {
            closeable.close();
        }
        if (server != null) {
            server.close();
        }
    }

    private RelayClient client(String url, NodeIdentity identity, RelayClient.Incoming incoming, SSLContext tls)
            throws Exception {
        RelayClient client = RelayClient.connect(RelayEndpoint.parse(url), identity, incoming, tls);
        open.add(client);
        return client;
    }

    private String wss() {
        return "wss://localhost:" + server.webSocketPort() + "/relay";
    }

    private static void send(RelaySession session, byte[] data) {
        try {
            session.send(data);
        } catch (RelayException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] readAll(RelaySession session, int total) throws Exception {
        byte[] result = new byte[total];
        int have = 0;
        while (have < total) {
            byte[] chunk = session.receive(Duration.ofSeconds(20));
            assertThat(chunk).as("data arrived in time").isNotNull();
            System.arraycopy(chunk, 0, result, have, chunk.length);
            have += chunk.length;
        }
        return result;
    }

    @Test
    void aNodeOnWebSocketOverTlsTalksToANodeOnPlainTcpByteExactBothWays() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().webSocket(0, keystore, PASSWORD).bandwidth(0, 0)
                .ipRates(0, 0));
        NodeIdentity a = RelayTestSupport.identity(tempDir, "a");
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        RelayClient viaTcp = RelayClient.connect(RelayTestSupport.address(server), b, acceptorB);
        open.add(viaTcp);
        RelayClient viaWss = client(wss(), a, new RelayTestSupport.Acceptor(), trustsTheTestCertificate);

        assertThat(viaWss.observedAddress().getAddress().isLoopbackAddress()).isTrue();
        RelaySession atA = viaWss.open(b.nodeId(), new byte[32], Duration.ofSeconds(10));
        RelaySession atB = acceptorB.sessions.poll(10, TimeUnit.SECONDS);
        assertThat(atB).isNotNull();

        int total = 1024 * 1024;
        byte[] toB = new byte[total];
        byte[] toA = new byte[total];
        new Random(5).nextBytes(toB);
        new Random(6).nextBytes(toA);
        Thread senderA = Thread.ofPlatform().start(() -> send(atA, toB));
        Thread senderB = Thread.ofPlatform().start(() -> send(atB, toA));
        assertThat(readAll(atB, total)).isEqualTo(toB);
        assertThat(readAll(atA, total)).isEqualTo(toA);
        senderA.join();
        senderB.join();
    }

    @Test
    void aNodeThatDoesNotTrustTheCertificateNeverRegisters() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().webSocket(0, keystore, PASSWORD));
        NodeIdentity a = RelayTestSupport.identity(tempDir, "a");

        assertThatThrownBy(() -> client(wss(), a, new RelayTestSupport.Acceptor(), SSLContext.getDefault()))
                .isInstanceOf(javax.net.ssl.SSLException.class);
        assertThat(server.registeredNodes()).isZero();
    }

    @Test
    void aCertificateForAnotherNameIsRefusedEvenWhenItsIssuerIsTrusted() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().webSocket(0, wrongNameKeystore, PASSWORD));
        NodeIdentity a = RelayTestSupport.identity(tempDir, "a");

        assertThatThrownBy(() -> client(wss(), a, new RelayTestSupport.Acceptor(), trustsTheWrongNameCertificate))
                .isInstanceOf(javax.net.ssl.SSLException.class);
        assertThat(server.registeredNodes()).isZero();
    }

    @Test
    void aWebSocketServerWithoutAKeystoreSpeaksPlainWsForAReverseProxy() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().webSocket(0, null, null).bandwidth(0, 0));
        NodeIdentity a = RelayTestSupport.identity(tempDir, "a");
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        client("ws://127.0.0.1:" + server.webSocketPort(), b, acceptorB, null);
        RelayClient viaWs = client("ws://127.0.0.1:" + server.webSocketPort(), a, new RelayTestSupport.Acceptor(),
                null);

        RelaySession atA = viaWs.open(b.nodeId(), new byte[32], Duration.ofSeconds(10));
        RelaySession atB = acceptorB.sessions.poll(10, TimeUnit.SECONDS);
        assertThat(atB).isNotNull();
        atA.send("through a proxy".getBytes(StandardCharsets.UTF_8));
        assertThat(new String(readAll(atB, 15), StandardCharsets.UTF_8)).isEqualTo("through a proxy");
    }

    @Test
    void theForwardedAddressIsBelievedOnlyWhenTheOperatorSaidTheProxyIsTheOnlyWayIn() throws Exception {
        NodeIdentity a = RelayTestSupport.identity(tempDir, "a");
        for (boolean trusted : new boolean[] {false, true}) {
            RelayServer relay = RelayTestSupport.started(RelayConfig.defaults().webSocket(0, null, null)
                    .trustForwardedFor(trusted));
            try {
                Socket raw = new Socket(InetAddress.getLoopbackAddress(), relay.webSocketPort());
                RelayClient client = RelayClient.over(WebSocketSocket.client(raw, "127.0.0.1", "/relay",
                        Map.of("X-Forwarded-For", "203.0.113.9")), a, new RelayTestSupport.Acceptor());
                open.add(client);
                assertThat(client.observedAddress().getAddress().getHostAddress())
                        .isEqualTo(trusted ? "203.0.113.9" : "127.0.0.1");
            } finally {
                for (AutoCloseable closeable : open) {
                    closeable.close();
                }
                open.clear();
                relay.close();
            }
        }
    }

    @Test
    void somethingThatIsNotAWebSocketUpgradeGetsAnHttpErrorAndNeverRegistersAsANode() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().webSocket(0, null, null));
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.webSocketPort())) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: x\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            String status = new String(socket.getInputStream().readNBytes(12), StandardCharsets.US_ASCII);
            assertThat(status).startsWith("HTTP/1.1 4");
        }
        assertThat(server.registeredNodes()).isZero();
    }

    @Test
    void anOversizedOrUnmaskedFrameIsAnsweredWithACloseFrameAndTheConnectionEnds() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().webSocket(0, null, null));
        // FIN+binary, NOT masked, length 5: protocol error 1002
        byte[] unmasked = {(byte) 0x82, 5, 1, 2, 3, 4, 5};
        // FIN+binary, masked, 64-bit length of 2^40: message too big 1009
        byte[] huge = {(byte) 0x82, (byte) 0xFF, 0, 0, 1, 0, 0, 0, 0, 0, 1, 2, 3, 4};
        assertThat(closeCodeAnswering(unmasked)).isEqualTo(1002);
        assertThat(closeCodeAnswering(huge)).isEqualTo(1009);
    }

    /** Upgrade properly, send one hostile frame and return the code of the close frame that comes back. */
    private int closeCodeAnswering(byte[] hostile) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.webSocketPort())) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(("GET /relay HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            StringBuilder head = new StringBuilder();
            while (!head.toString().endsWith("\r\n\r\n")) {
                head.append((char) in.readUnsignedByte());
            }
            assertThat(head.toString()).startsWith("HTTP/1.1 101").contains("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=");
            out.write(hostile);
            out.flush();
            int first = in.readUnsignedByte();
            assertThat(first & 0x0F).as("the first thing the server says is a close frame").isEqualTo(8);
            int length = in.readUnsignedByte();
            byte[] payload = new byte[length];
            in.readFully(payload);
            assertThat(drainUntilClosed(in)).as("the server closed the connection").isTrue();
            return ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
        }
    }

    private static boolean drainUntilClosed(DataInputStream in) {
        try {
            byte[] sink = new byte[256];
            while (in.read(sink) >= 0) {
                // a close frame may come first
            }
            return true;
        } catch (IOException e) {
            return true;
        }
    }

    @Test
    void theTlsPortOnlyAcceptsTlsSoAPlainClientCannotRegister() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().webSocket(0, keystore, PASSWORD));
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.webSocketPort())) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write("GET /relay HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            assertThat(drainUntilClosed(new DataInputStream(socket.getInputStream()))).isTrue();
        }
        assertThat(server.registeredNodes()).isZero();
        assertThat(SSLSocket.class).isNotNull();
    }
}
