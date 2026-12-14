package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.identity.NodeIdentity;
import java.io.DataInputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RelayServerTest {

    @TempDir
    Path tempDir;

    private RelayServer server;
    private final java.util.List<AutoCloseable> open = new java.util.ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : open) {
            closeable.close();
        }
        if (server != null) {
            server.close();
        }
    }

    private RelayClient client(NodeIdentity identity, RelayClient.Incoming incoming) throws Exception {
        RelayClient client = RelayClient.connect(RelayTestSupport.address(server), identity, incoming);
        open.add(client);
        return client;
    }

    @Test
    void aNodeThatSignsTheChallengeIsRegisteredAndToldItsOwnAddress() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults());
        NodeIdentity node = RelayTestSupport.identity(tempDir, "a");

        RelayClient client = client(node, new RelayTestSupport.Acceptor());

        assertThat(client.isConnected()).isTrue();
        assertThat(client.observedAddress()).isNotNull();
        assertThat(client.observedAddress().getAddress().isLoopbackAddress()).isTrue();
        assertThat(client.observedAddress().getPort()).isPositive();
    }

    @Test
    void overIpv6TheObservedAddressIsTheNodesIpv6AddressOverTcpAndUdp() throws Exception {
        java.net.InetAddress v6 = java.net.InetAddress.getByName("::1");
        server = new RelayServer(RelayConfig.defaults().bindAddress("::1").ports(0, 0, 0).ipRates(0, 0));
        server.start();
        NodeIdentity node = RelayTestSupport.identity(tempDir, "six");

        RelayClient client = RelayClient.connect(new InetSocketAddress(v6, server.tcpPort()), node,
                new RelayTestSupport.Acceptor());
        open.add(client);
        InetSocketAddress overUdp = RelayClient.observedUdpAddress(new InetSocketAddress(v6, server.udpPort()),
                Duration.ofSeconds(5));

        assertThat(client.observedAddress().getAddress()).isInstanceOf(java.net.Inet6Address.class)
                .isEqualTo(v6);
        assertThat(overUdp.getAddress()).isInstanceOf(java.net.Inet6Address.class).isEqualTo(v6);
        assertThat(overUdp.getPort()).isPositive();
    }

    @Test
    void aSignatureFromAnotherKeyIsRefusedSoNobodyCanClaimSomeoneElsesNodeId() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults());
        NodeIdentity victim = RelayTestSupport.identity(tempDir, "victim");
        NodeIdentity attacker = RelayTestSupport.identity(tempDir, "attacker");
        RelayClient legit = client(victim, new RelayTestSupport.Acceptor());

        try (Socket socket = new Socket()) {
            socket.connect(RelayTestSupport.address(server), 5000);
            socket.setSoTimeout(5000);
            var out = socket.getOutputStream();
            var in = new DataInputStream(socket.getInputStream());
            new RelayFrame(RelayFrame.HELLO, ByteBuffer.allocate(33).put((byte) RelayFrame.VERSION)
                    .put(victim.nodeId()).array()).writeTo(out);
            RelayFrame challenge = RelayFrame.readFrom(in);
            assertThat(challenge.type()).isEqualTo(RelayFrame.CHALLENGE);
            byte[] message = RelayServer.authMessage(challenge.payload(), victim.nodeId());
            new RelayFrame(RelayFrame.AUTH, attacker.sign(message)).writeTo(out);

            RelayFrame answer = RelayFrame.readFrom(in);

            assertThat(answer.type()).isEqualTo(RelayFrame.ERROR);
            assertThat(answer.payload()[0]).isEqualTo((byte) RelayFrame.ERR_AUTH);
        }
        assertThat(legit.isConnected()).as("the real node stays registered").isTrue();
        RelayTestSupport.Acceptor target = new RelayTestSupport.Acceptor();
        RelayClient other = client(RelayTestSupport.identity(tempDir, "other"), target);
        assertThat(other.open(victim.nodeId(), new byte[32], Duration.ofSeconds(10))).isNotNull();
    }

    @Test
    void aRequestForARegisteredNodeIsForwardedAndBytesFlowBothWays() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults());
        NodeIdentity a = RelayTestSupport.identity(tempDir, "a");
        NodeIdentity b = RelayTestSupport.identity(tempDir, "b");
        RelayTestSupport.Acceptor acceptorB = new RelayTestSupport.Acceptor();
        client(b, acceptorB);
        RelayClient clientA = client(a, new RelayTestSupport.Acceptor());
        byte[] tag = new byte[32];
        java.util.Arrays.fill(tag, (byte) 7);

        RelaySession fromA = clientA.open(b.nodeId(), tag, Duration.ofSeconds(10));
        RelaySession atB = acceptorB.sessions.poll(10, TimeUnit.SECONDS);

        assertThat(atB).isNotNull();
        assertThat(acceptorB.tags.get(0)).isEqualTo(tag);
        fromA.send(new byte[] {1, 2, 3});
        assertThat(atB.receive(Duration.ofSeconds(10))).containsExactly(1, 2, 3);
        atB.send(new byte[] {9, 8});
        assertThat(fromA.receive(Duration.ofSeconds(10))).containsExactly(9, 8);
    }

    @Test
    void anUnknownNodeAnOfflineNodeAndARefusingNodeAreIndistinguishable() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().pendingConnectMillis(3000));
        RelayClient asker = client(RelayTestSupport.identity(tempDir, "asker"), new RelayTestSupport.Acceptor());
        NodeIdentity refusing = RelayTestSupport.identity(tempDir, "refusing");
        RelayTestSupport.Acceptor refuser = new RelayTestSupport.Acceptor();
        refuser.accepting = false;
        client(refusing, refuser);
        NodeIdentity gone = RelayTestSupport.identity(tempDir, "gone");
        RelayClient goneClient = client(gone, new RelayTestSupport.Acceptor());
        goneClient.close();

        RelayException unknown = catchRelay(() -> asker.open(new byte[32], new byte[32], Duration.ofSeconds(10)));
        RelayException offline = catchRelay(() -> asker.open(gone.nodeId(), new byte[32], Duration.ofSeconds(10)));
        RelayException refused = catchRelay(() -> asker.open(refusing.nodeId(), new byte[32], Duration.ofSeconds(10)));

        assertThat(unknown.code()).isEqualTo(RelayFrame.ERR_UNAVAILABLE);
        assertThat(offline.code()).isEqualTo(unknown.code());
        assertThat(refused.code()).isEqualTo(unknown.code());
        assertThat(offline.getMessage()).isEqualTo(unknown.getMessage());
        assertThat(refused.getMessage()).isEqualTo(unknown.getMessage());
    }

    private static RelayException catchRelay(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(call);
        assertThat(thrown).isInstanceOf(RelayException.class);
        return (RelayException) thrown;
    }

    @Test
    void connectingToAnAddressWithNoRelayIsAnIoErrorNotAHang() {
        assertThatThrownBy(() -> {
            try (RelayClient ignored = RelayClient.connect(new InetSocketAddress("127.0.0.1", 1),
                    RelayTestSupport.identity(tempDir, "x"), new RelayTestSupport.Acceptor())) {
                // not reached
            }
        }).isInstanceOf(java.io.IOException.class);
    }
}
