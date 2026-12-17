package com.example.jtorrent.net;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class HappyEyeballsTest {

    private static final InetAddress V6 = addr("2001:db8::1");
    private static final InetAddress V6B = addr("2001:db8::2");
    private static final InetAddress V4 = addr("192.0.2.1");
    private static final InetAddress V4B = addr("192.0.2.2");

    private static void pause(long millis) throws IOException {
        try {
            // waits on a latch nobody opens: the time passes, nothing is polled
            new java.util.concurrent.CountDownLatch(1).await(millis, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    private static InetAddress addr(String text) {
        try {
            return InetAddress.getByName(text);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void theOrderIsIpv6ThenIpv4AndSoOnAlternating() {
        assertThat(HappyEyeballs.interleaved(List.of(V4, V4B, V6, V6B))).containsExactly(V6, V4, V6B, V4B);
        assertThat(HappyEyeballs.interleaved(List.of(V4, V4B))).containsExactly(V4, V4B);
        assertThat(HappyEyeballs.interleaved(List.of(V6, V4, V4B))).containsExactly(V6, V4, V4B);
    }

    @Test
    void aBrokenIpv6RouteCostsOnlyTheDelayNotTheWholeTimeout() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            long start = System.nanoTime();
            try (Socket socket = HappyEyeballs.connect(List.of(V6, V4), 80, 20_000, 100, (address, timeout) -> {
                if (address.getAddress() == V6) {
                    pause(15_000); // a route that swallows the packets
                    throw new IOException("timed out");
                }
                return new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
            })) {
                long took = (System.nanoTime() - start) / 1_000_000;
                assertThat(socket.isConnected()).isTrue();
                assertThat(took).as("milliseconds").isGreaterThanOrEqualTo(90).isLessThan(3_000);
            }
        }
    }

    @Test
    void aFastIpv6AnswerNeverStartsTheIpv4Attempt() throws Exception {
        List<InetAddress> tried = new CopyOnWriteArrayList<>();
        try (ServerSocket server = new ServerSocket(0);
                Socket socket = HappyEyeballs.connect(List.of(V4, V6), 80, 5_000, 300, (address, timeout) -> {
                    tried.add(address.getAddress());
                    return new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
                })) {
            assertThat(socket.isConnected()).isTrue();
            pause(500); // long enough for a second attempt, if one were wrongly made
            assertThat(tried).containsExactly(V6);
        }
    }

    @Test
    void anAttemptThatFailsAtOnceMakesTheNextOneStartAtOnce() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            long start = System.nanoTime();
            try (Socket socket = HappyEyeballs.connect(List.of(V6, V4), 80, 20_000, 10_000, (address, timeout) -> {
                if (address.getAddress().getAddress().length == 16) {
                    throw new IOException("network unreachable");
                }
                return new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
            })) {
                assertThat((System.nanoTime() - start) / 1_000_000).as("milliseconds").isLessThan(2_000);
            }
        }
    }

    @Test
    void whenEveryAddressFailsTheLastReasonIsThrown() {
        assertThatThrownBy(() -> HappyEyeballs.connect(List.of(V6, V4), 80, 5_000, 50, (address, timeout) -> {
            throw new IOException("refused " + address.getAddress().getHostAddress());
        })).isInstanceOf(IOException.class).hasMessageContaining("refused");
    }

    @Test
    void whenNoneAnswersInTimeItIsATimeout() {
        assertThatThrownBy(() -> HappyEyeballs.connect(List.of(V6, V4), 80, 400, 100, (address, timeout) -> {
            pause(5_000);
            throw new IOException("late");
        })).isInstanceOf(java.net.SocketTimeoutException.class);
    }

    @Test
    void aRealNameOnTheLoopbackConnects() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket socket = HappyEyeballs.connect("127.0.0.1", server.getLocalPort(), 5_000)) {
            assertThat(socket.getRemoteSocketAddress()).isEqualTo(new InetSocketAddress("127.0.0.1", server.getLocalPort()));
        }
    }
}
