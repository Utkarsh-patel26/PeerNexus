package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** With more than one transport the connection tries them all at once and keeps the first that connects. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TransportRaceTest {

    /** A socket whose connect waits, then connects (to the real server) or fails. */
    private static final class Slow extends Socket {
        private final long millis;
        private final boolean succeed;
        final AtomicBoolean closedFlag = new AtomicBoolean();

        Slow(long millis, boolean succeed) {
            this.millis = millis;
            this.succeed = succeed;
        }

        @Override
        public void connect(SocketAddress endpoint, int timeout) throws IOException {
            try {
                new java.util.concurrent.CountDownLatch(1).await(millis, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            if (!succeed) {
                throw new ConnectException("this path is filtered");
            }
            super.connect(endpoint, timeout);
        }

        @Override
        public synchronized void close() throws IOException {
            closedFlag.set(true);
            super.close();
        }
    }

    private static PeerConnection connection(List<Supplier<Socket>> transports) {
        PeerConnection c = new PeerConnection(new byte[20], "-PN0100-racerracerrac".substring(0, 20).getBytes());
        c.useTransports(transports);
        return c;
    }

    @Test
    void aTransportThatHangsDoesNotDelayOneThatWorks() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());
            Slow hanging = new Slow(5_000, false);
            PeerConnection c = connection(List.of(() -> hanging, Socket::new));

            long started = System.nanoTime();
            c.connect(address, 20_000);

            assertThat(Duration.ofNanos(System.nanoTime() - started)).as("did not wait for the failing path")
                    .isLessThan(Duration.ofSeconds(3));
            assertThat(c.isConnected()).isTrue();
            c.close();
        }
    }

    @Test
    void theOrderOfTheListDoesNotDecideTheWinner() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());
            Slow late = new Slow(4_000, true);
            Socket quick = new Socket();
            PeerConnection c = connection(List.of(() -> late, () -> quick));

            long started = System.nanoTime();
            c.connect(address, 20_000);

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
            assertThat(quick.isConnected()).as("the quick path won").isTrue();
            await().atMost(Duration.ofSeconds(15)).untilAsserted(
                    () -> assertThat(late.closedFlag).as("the slow one is closed when it finally connects").isTrue());
            c.close();
        }
    }

    @Test
    void theFirstTransportWinsWhenItConnectsWithinTheHeadStart() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());
            Slow tcp = new Slow(100, true); // slower than the second path, but inside its head start
            Socket other = new Socket();
            java.util.concurrent.atomic.AtomicBoolean otherTried = new java.util.concurrent.atomic.AtomicBoolean();
            PeerConnection c = connection(List.of(() -> tcp, () -> {
                otherTried.set(true);
                return other;
            }));

            c.connect(address, 20_000);

            assertThat(tcp.isConnected()).as("the first transport carries the connection").isTrue();
            assertThat(otherTried).as("the second was never started").isFalse();
            c.close();
        }
    }

    @Test
    void theSecondTransportTakesOverWhenTheFirstDoesNotConnectInTime() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());
            Slow blocked = new Slow(5_000, false);
            Socket other = new Socket();
            PeerConnection c = connection(List.of(() -> blocked, () -> other));

            long started = System.nanoTime();
            c.connect(address, 20_000);

            assertThat(other.isConnected()).isTrue();
            assertThat(Duration.ofNanos(System.nanoTime() - started)).as("after the head start, not after the timeout")
                    .isLessThan(Duration.ofSeconds(3));
            c.close();
        }
    }

    @Test
    void whenEveryTransportFailsTheConnectFailsWithAConnectException() throws Exception {
        InetSocketAddress nowhere = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
        PeerConnection c = connection(List.of(() -> new Slow(50, false), () -> new Slow(100, false)));

        assertThatThrownBy(() -> c.connect(nowhere, 2_000)).isInstanceOf(IOException.class);
        assertThat(c.isConnected()).isFalse();
    }
}
