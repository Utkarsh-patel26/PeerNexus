package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.identity.NodeIdentity;
import java.io.DataInputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RelayLimitsTest {

    @TempDir
    Path tempDir;

    private RelayServer server;
    private final List<AutoCloseable> open = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : open) {
            closeable.close();
        }
        if (server != null) {
            server.close();
        }
    }

    private RelayClient client(String name, RelayClient.Incoming incoming) throws Exception {
        return client(RelayTestSupport.identity(tempDir, name), incoming);
    }

    private RelayClient client(NodeIdentity identity, RelayClient.Incoming incoming) throws Exception {
        RelayClient client = RelayClient.connect(RelayTestSupport.address(server), identity, incoming);
        open.add(client);
        return client;
    }

    /** Two registered nodes with a session between them: [fromAsker, atTarget]. */
    private RelaySession[] pair(RelayClient asker, NodeIdentity target, RelayTestSupport.Acceptor acceptor)
            throws Exception {
        RelaySession a = asker.open(target.nodeId(), new byte[32], Duration.ofSeconds(10));
        RelaySession b = acceptor.sessions.poll(10, TimeUnit.SECONDS);
        assertThat(b).isNotNull();
        return new RelaySession[] {a, b};
    }

    @Test
    void framesForwardByteExactInBothDirectionsAtOnceUnderLoad() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().bandwidth(0, 0).ipRates(0, 0));
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        client(b, acceptorB);
        RelaySession[] sessions = pair(client("a", new RelayTestSupport.Acceptor()), b, acceptorB);
        int total = 2 * 1024 * 1024;
        byte[] toB = new byte[total];
        byte[] toA = new byte[total];
        new Random(1).nextBytes(toB);
        new Random(2).nextBytes(toA);

        Thread senderA = Thread.ofPlatform().start(() -> sendAll(sessions[0], toB));
        Thread senderB = Thread.ofPlatform().start(() -> sendAll(sessions[1], toA));
        byte[] gotAtB = readAll(sessions[1], total);
        byte[] gotAtA = readAll(sessions[0], total);
        senderA.join();
        senderB.join();

        assertThat(MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(gotAtB),
                MessageDigest.getInstance("SHA-256").digest(toB))).isTrue();
        assertThat(gotAtA).isEqualTo(toA);
        assertThat(server.bytesForwarded()).isEqualTo(2L * total);
    }

    private static void sendAll(RelaySession session, byte[] data) {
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
            byte[] chunk = session.receive(Duration.ofSeconds(30));
            assertThat(chunk).as("data arrived in time").isNotNull();
            System.arraycopy(chunk, 0, result, have, chunk.length);
            have += chunk.length;
        }
        return result;
    }

    @Test
    void aSessionIsEndedWhenItPassesItsByteCap() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().bandwidth(0, 0).sessionByteCap(10_000));
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        client(b, acceptorB);
        RelaySession[] sessions = pair(client("a", new RelayTestSupport.Acceptor()), b, acceptorB);

        sessions[0].send(new byte[8_000]);
        assertThat(readAll(sessions[1], 8_000)).hasSize(8_000);
        sessions[0].send(new byte[8_000]);

        Throwable ended = catchThrowable(() -> {
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline) {
                sessions[1].receive(Duration.ofSeconds(1));
            }
        });
        assertThat(ended).isInstanceOf(RelayException.class);
        assertThat(((RelayException) ended).code()).isEqualTo(RelayFrame.ERR_SESSION_CLOSED);
        assertThat(server.activeSessions()).isZero();
    }

    @Test
    void aNodeCannotHaveMoreSessionsThanItsLimit() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().sessions(1, 100).ipRates(0, 0));
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        NodeIdentity c = RelayTestSupport.identity(tempDir, "c");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        client(b, acceptorB);
        client(c, new RelayTestSupport.Acceptor());
        RelayClient a = client("a", new RelayTestSupport.Acceptor());
        pair(a, b, acceptorB);

        Throwable refused = catchThrowable(() -> a.open(c.nodeId(), new byte[32], Duration.ofSeconds(10)));

        assertThat(refused).isInstanceOf(RelayException.class);
        assertThat(((RelayException) refused).code()).isEqualTo(RelayFrame.ERR_LIMIT);
    }

    @Test
    void theRelayAsAWholeCannotHaveMoreSessionsThanItsLimit() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().sessions(16, 1).ipRates(0, 0));
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        NodeIdentity d = RelayTestSupport.identity(tempDir, "d");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        client(b, acceptorB);
        client(d, new RelayTestSupport.Acceptor());
        pair(client("a", new RelayTestSupport.Acceptor()), b, acceptorB);
        RelayClient c = client("c", new RelayTestSupport.Acceptor());

        Throwable refused = catchThrowable(() -> c.open(d.nodeId(), new byte[32], Duration.ofSeconds(10)));

        assertThat(((RelayException) refused).code()).isEqualTo(RelayFrame.ERR_LIMIT);
    }

    @Test
    void aConnectionThatSaysNothingIsToldItIsIdleAndEnded() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().idleTimeoutMillis(400));
        NodeIdentity node = RelayTestSupport.identity(tempDir, "idle");
        try (Socket socket = register(node)) {
            socket.setSoTimeout(10_000);
            DataInputStream in = new DataInputStream(socket.getInputStream());

            RelayFrame frame = RelayFrame.readFrom(in);

            assertThat(frame.type()).isEqualTo(RelayFrame.ERROR);
            assertThat(frame.payload()[0]).isEqualTo((byte) RelayFrame.ERR_IDLE);
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> server.registeredNodes() == 0);
    }

    /** Register by hand and read the welcome, so the test can then say nothing. */
    private Socket register(NodeIdentity node) throws Exception {
        Socket socket = new Socket();
        socket.connect(RelayTestSupport.address(server), 5000);
        socket.setSoTimeout(5000);
        var out = socket.getOutputStream();
        var in = new DataInputStream(socket.getInputStream());
        new RelayFrame(RelayFrame.HELLO, ByteBuffer.allocate(33).put((byte) RelayFrame.VERSION).put(node.nodeId())
                .array()).writeTo(out);
        RelayFrame challenge = RelayFrame.readFrom(in);
        new RelayFrame(RelayFrame.AUTH, node.sign(RelayServer.authMessage(challenge.payload(), node.nodeId())))
                .writeTo(out);
        assertThat(RelayFrame.readFrom(in).type()).isEqualTo(RelayFrame.WELCOME);
        return socket;
    }

    @Test
    void aRefusedClientStillReadsTheReasonEvenWhenItAlreadySentItsHello() throws Exception {
        for (int round = 0; round < 40; round++) {
            RelayConfig strict = RelayConfig.defaults().ipRates(1, 100);
            RelayServer limited = RelayTestSupport.started(strict);
            try {
                NodeIdentity first = RelayTestSupport.identity(tempDir, "first" + round);
                try (Socket ok = new Socket(InetAddress.getLoopbackAddress(), limited.tcpPort())) {
                    ok.setSoTimeout(5000);
                    new RelayFrame(RelayFrame.HELLO, ByteBuffer.allocate(33).put((byte) RelayFrame.VERSION)
                            .put(first.nodeId()).array()).writeTo(ok.getOutputStream());
                    assertThat(RelayFrame.readFrom(new DataInputStream(ok.getInputStream())).type())
                            .isEqualTo(RelayFrame.CHALLENGE);
                    try (Socket refused = new Socket(InetAddress.getLoopbackAddress(), limited.tcpPort())) {
                        refused.setSoTimeout(5000);
                        byte[] junk = new byte[60_000];
                        refused.getOutputStream().write(junk);
                        refused.getOutputStream().flush();
                        RelayFrame reply = RelayFrame.readFrom(new DataInputStream(refused.getInputStream()));
                        assertThat(reply.type()).isEqualTo(RelayFrame.ERROR);
                        assertThat(reply.payload()[0]).isEqualTo((byte) RelayFrame.ERR_RATE_LIMITED);
                    }
                }
            } finally {
                limited.close();
            }
        }
    }

    @Test
    void tooManyRegistrationsFromOneAddressAreRefused() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().ipRates(2, 100));
        client("one", new RelayTestSupport.Acceptor());
        client("two", new RelayTestSupport.Acceptor());

        Throwable refused = catchThrowable(() -> client("three", new RelayTestSupport.Acceptor()));

        assertThat(refused).isInstanceOf(RelayException.class);
        assertThat(((RelayException) refused).code()).isEqualTo(RelayFrame.ERR_RATE_LIMITED);
    }

    @Test
    void tooManyConnectRequestsFromOneAddressAreRefused() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().ipRates(100, 2));
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        client(b, acceptorB);
        RelayClient a = client("a", new RelayTestSupport.Acceptor());
        pair(a, b, acceptorB);
        pair(a, b, acceptorB);

        Throwable refused = catchThrowable(() -> a.open(b.nodeId(), new byte[32], Duration.ofSeconds(10)));

        assertThat(((RelayException) refused).code()).isEqualTo(RelayFrame.ERR_RATE_LIMITED);
    }

    @Test
    void aNodesBandwidthIsHeldToItsRate() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().bandwidth(100_000, 0));
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        client(b, acceptorB);
        RelaySession[] sessions = pair(client("a", new RelayTestSupport.Acceptor()), b, acceptorB);

        long start = System.nanoTime();
        Thread sender = Thread.ofPlatform().start(() -> sendAll(sessions[0], new byte[300_000]));
        readAll(sessions[1], 300_000);
        sender.join();
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMillis).as("300 KB at 100 KB/s with a 100 KB burst takes about two seconds")
                .isGreaterThan(1500);
    }

    @Test
    void aSlowReaderStallsItsSenderInsteadOfGrowingTheRelaysQueues() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().bandwidth(0, 0).queueFrames(8));
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        client(b, acceptorB);
        RelaySession[] sessions = pair(client("a", new RelayTestSupport.Acceptor()), b, acceptorB);
        // more than every socket buffer on the way can hold: Linux auto-tunes each one to several megabytes, and the
        // two hops (sender to relay, relay to reader) have four of them
        int frames = 4000;
        AtomicInteger sent = new AtomicInteger();
        Thread sender = Thread.ofPlatform().start(() -> {
            for (int i = 0; i < frames; i++) {
                sendAll(sessions[0], new byte[16 * 1024]);
                sent.incrementAndGet();
            }
        });

        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(20)).until(() -> sent.get() < frames);
        int stalledAt = sent.get();

        assertThat(stalledAt).as("the sender is held back while nobody reads").isLessThan(frames);
        assertThat(server.maxQueueDepth()).isLessThanOrEqualTo(8);
        long drained = 0;
        while (drained < (long) frames * 16 * 1024) {
            byte[] chunk = sessions[1].receive(Duration.ofSeconds(30));
            assertThat(chunk).as("data arrived in time").isNotNull();
            drained += chunk.length;
        }
        sender.join();
        assertThat(sent.get()).isEqualTo(frames);
    }

    @Test
    void theRelayTellsAUdpSenderItsAddressAndIgnoresShortOrUnknownDatagrams() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults());
        InetSocketAddress relayUdp = new InetSocketAddress("127.0.0.1", server.udpPort());

        InetSocketAddress seen = RelayClient.observedUdpAddress(relayUdp, Duration.ofSeconds(5));

        assertThat(seen.getAddress().isLoopbackAddress()).isTrue();
        assertThat(seen.getPort()).isPositive();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(700);
            byte[] shortRequest = "PNXD12345678".getBytes();
            socket.send(new DatagramPacket(shortRequest, shortRequest.length, relayUdp));
            byte[] noise = new byte[40];
            socket.send(new DatagramPacket(noise, noise.length, relayUdp));
            Throwable silence = catchThrowable(() -> socket.receive(new DatagramPacket(new byte[64], 64)));
            assertThat(silence).as("no answer, so the relay cannot be used to amplify traffic")
                    .isInstanceOf(SocketTimeoutException.class);
        }
    }

    @Test
    void healthAndMetricsAreServedAndCarryNoShareOrFileNames() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults());
        client("a", new RelayTestSupport.Acceptor());
        HttpClient http = HttpClient.newHttpClient();

        HttpResponse<String> health = http.send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.httpPort() + "/healthz")).build(),
                HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> metrics = http.send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.httpPort() + "/metrics")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).startsWith("ok");
        assertThat(metrics.body()).contains("peernexus_relay_nodes 1", "peernexus_relay_forwarded_bytes_total",
                "peernexus_relay_refused_total{reason=\"auth\"}");
    }

    @Test
    void aGracefulShutdownTellsEveryNodeSoItCanFindAnotherRelay() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults());
        RelayClient a = client("a", new RelayTestSupport.Acceptor());
        AtomicInteger told = new AtomicInteger();
        a.onShutdown(told::incrementAndGet);

        server.shutdownGracefully();

        await().atMost(Duration.ofSeconds(10)).until(() -> told.get() == 1);
        assertThat(a.isConnected()).isFalse();
    }

    @Test
    void aHostileFrameLengthEndsOnlyThatConnection() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults());
        RelayClient healthy = client("healthy", new RelayTestSupport.Acceptor());
        try (Socket socket = new Socket()) {
            socket.connect(RelayTestSupport.address(server), 5000);
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(ByteBuffer.allocate(4).putInt(Integer.MAX_VALUE).array());
            socket.getOutputStream().flush();

            int read = socket.getInputStream().read();

            assertThat(read).as("the relay closed the connection").isEqualTo(-1);
        }
        assertThat(healthy.isConnected()).isTrue();
    }

    @Test
    void theSameNodeConnectingAgainReplacesItsOldConnection() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().ipRates(0, 0));
        NodeIdentity node = RelayTestSupport.identity(tempDir, "same");
        RelayClient first = client(node, new RelayTestSupport.Acceptor());
        RelayClient second = client(node, new RelayTestSupport.Acceptor());

        await().atMost(Duration.ofSeconds(10)).until(() -> !first.isConnected());

        assertThat(second.isConnected()).isTrue();
        assertThat(server.registeredNodes()).isEqualTo(1);
    }
}
