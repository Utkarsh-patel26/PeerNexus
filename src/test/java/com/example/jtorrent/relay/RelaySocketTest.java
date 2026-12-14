package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.net.RelaySocket;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A relay session used as a socket, the way the transfer uses it. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RelaySocketTest {

    @TempDir
    Path tempDir;

    private RelayServer server;
    private RelayClient clientA;
    private RelayClient clientB;
    private NodeIdentity a;
    private NodeIdentity b;
    private final RelayTestSupport.Acceptor acceptor = new RelayTestSupport.Acceptor();

    @BeforeEach
    void setUp() throws Exception {
        server = RelayTestSupport.started(RelayConfig.defaults().ipRates(0, 0));
        a = RelayTestSupport.identity(tempDir, "a");
        b = RelayTestSupport.identity(tempDir, "b");
        RelayEndpoint endpoint = RelayEndpoint.parse("tcp://127.0.0.1:" + server.tcpPort());
        clientB = RelayClient.connect(endpoint, b, acceptor, null);
        clientA = RelayClient.connect(endpoint, a, new RelayTestSupport.Acceptor(), null);
    }

    @AfterEach
    void tearDown() {
        clientA.close();
        clientB.close();
        server.close();
    }

    private RelaySocket dialB() {
        return new RelaySocket((remote, timeout) -> {
            RelaySession session = clientA.open(b.nodeId(), new byte[32], Duration.ofSeconds(10));
            return new RelaySocket.Opened(session, b.nodeId(), null);
        });
    }

    private RelaySocket acceptedAtB() throws Exception {
        RelaySession session = acceptor.sessions.poll(10, TimeUnit.SECONDS);
        assertThat(session).isNotNull();
        return new RelaySocket(session, a.nodeId(), null);
    }

    @Test
    void closingASocketEndsTheReadThatWaitsInItAtOnce() throws Exception {
        try (RelaySocket dialled = dialB()) {
            dialled.connect(RelaySocket.addressOf(b.nodeId()), 10_000);
            try (RelaySocket accepted = acceptedAtB()) {
                dialled.setSoTimeout(0); // no timeout: only the close can end the wait
                java.util.concurrent.CompletableFuture<Integer> read = java.util.concurrent.CompletableFuture
                        .supplyAsync(() -> {
                            try {
                                return dialled.getInputStream().read();
                            } catch (IOException e) {
                                return -2;
                            }
                        });
                org.awaitility.Awaitility.await().pollDelay(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5))
                        .until(() -> !read.isDone());

                dialled.close();

                assertThat(read.get(10, TimeUnit.SECONDS)).as("the read ended, with end of stream or an error")
                        .isLessThan(0);
            }
        }
    }

    @Test
    void bytesGoBothWaysAndEachSideSeesTheMadeUpAddressOfTheOther() throws Exception {
        try (RelaySocket dialled = dialB()) {
            dialled.connect(RelaySocket.addressOf(b.nodeId()), 10_000);
            try (RelaySocket accepted = acceptedAtB()) {
                dialled.getOutputStream().write("hello".getBytes());
                dialled.getOutputStream().flush();
                accepted.setSoTimeout(5_000);
                assertThat(accepted.getInputStream().readNBytes(5)).isEqualTo("hello".getBytes());

                accepted.getOutputStream().write("back".getBytes());
                accepted.getOutputStream().flush();
                dialled.setSoTimeout(5_000);
                assertThat(dialled.getInputStream().readNBytes(4)).isEqualTo("back".getBytes());

                assertThat(RelaySocket.isRelayAddress((InetSocketAddress) dialled.getRemoteSocketAddress())).isTrue();
                assertThat(accepted.getRemoteSocketAddress()).isEqualTo(RelaySocket.addressOf(a.nodeId()));
                assertThat(accepted.getRemoteSocketAddress()).isNotEqualTo(dialled.getRemoteSocketAddress());
                assertThat(dialled.isConnected()).isTrue();
            }
        }
    }

    @Test
    void aReadWithNothingComingTimesOutAndClosingOneSideEndsTheOther() throws Exception {
        try (RelaySocket dialled = dialB()) {
            dialled.connect(RelaySocket.addressOf(b.nodeId()), 10_000);
            RelaySocket accepted = acceptedAtB();
            dialled.setSoTimeout(300);
            assertThatThrownBy(() -> dialled.getInputStream().read()).isInstanceOf(SocketTimeoutException.class);

            accepted.close();

            dialled.setSoTimeout(5_000);
            assertThat(dialled.getInputStream().read()).as("end of stream").isEqualTo(-1);
            assertThat(accepted.isClosed()).isTrue();
        }
    }

    @Test
    void onlyAMadeUpAddressCanBeConnectedAndOnlyOnce() throws Exception {
        try (RelaySocket socket = dialB()) {
            assertThatThrownBy(() -> socket.connect(new InetSocketAddress("203.0.113.5", 6881), 1_000))
                    .isInstanceOf(IOException.class).hasMessageContaining("Not a relayed peer");
            assertThatThrownBy(() -> socket.getInputStream()).as("not connected yet").isInstanceOf(IOException.class);
            socket.connect(RelaySocket.addressOf(b.nodeId()), 10_000);
            assertThatThrownBy(() -> socket.connect(RelaySocket.addressOf(b.nodeId()), 1_000))
                    .isInstanceOf(IOException.class).hasMessageContaining("already open");
        }
    }

    @Test
    void anOpenerThatFailsFailsTheConnectAndLeavesTheSocketUnconnected() throws Exception {
        try (RelaySocket socket = new RelaySocket((remote, timeout) -> {
            throw new IOException("no relay reaches it");
        })) {
            assertThatThrownBy(() -> socket.connect(RelaySocket.addressOf(b.nodeId()), 1_000))
                    .hasMessageContaining("no relay reaches it");
            assertThat(socket.isConnected()).isFalse();
        }
    }

    @Test
    void theClosingHookRunsOnceWhenTheSocketCloses() throws Exception {
        java.util.concurrent.atomic.AtomicInteger closed = new java.util.concurrent.atomic.AtomicInteger();
        RelaySession session = clientA.open(b.nodeId(), new byte[32], Duration.ofSeconds(10));
        RelaySocket socket = new RelaySocket(session, b.nodeId(), closed::incrementAndGet);

        socket.close();
        socket.close();

        assertThat(closed.get()).isEqualTo(1);
    }
}
