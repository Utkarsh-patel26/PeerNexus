package com.example.jtorrent.holepunch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TcpPuncherTest {

    private static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    private static List<Candidate> at(int port) {
        return List.of(new Candidate(new InetSocketAddress(InetAddress.getLoopbackAddress(), port),
                Candidate.Kind.HOST));
    }

    @Test
    void anAttemptThatIsRefusedIsRetriedUntilTheOtherSideIsListeningAndThenConnects() throws Exception {
        int serverPort = freePort();
        int clientPort = freePort();
        CompletableFuture<Optional<Socket>> client = CompletableFuture.supplyAsync(() -> {
            try {
                return TcpPuncher.simultaneousOpen(clientPort, at(serverPort), Duration.ofSeconds(15));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        // nobody is listening yet: the first attempts are refused
        await().pollDelay(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).until(() -> !client.isDone());
        try (ServerSocket server = new ServerSocket(serverPort, 1, InetAddress.getLoopbackAddress());
                Socket accepted = server.accept()) {
            Optional<Socket> connected = client.get(10, TimeUnit.SECONDS);
            assertThat(connected).isPresent();
            try (Socket socket = connected.get()) {
                assertThat(socket.getLocalPort()).as("it left from the listening port").isEqualTo(clientPort);
                assertThat(accepted.getPort()).isEqualTo(clientPort);
            }
        }
    }

    @Test
    void bothNodesConnectingToEachOtherAtTheSameTimeEndUpWithOneWorkingConnection() throws Exception {
        int portA = freePort();
        int portB = freePort();
        CompletableFuture<Optional<Socket>> a = CompletableFuture.supplyAsync(() -> open(portA, portB));
        CompletableFuture<Optional<Socket>> b = CompletableFuture.supplyAsync(() -> open(portB, portA));

        Optional<Socket> sa = a.get(20, TimeUnit.SECONDS);
        Optional<Socket> sb = b.get(20, TimeUnit.SECONDS);

        assertThat(sa).isPresent();
        assertThat(sb).isPresent();
        try (Socket x = sa.get(); Socket y = sb.get()) {
            x.getOutputStream().write(new byte[] {42});
            x.getOutputStream().flush();
            assertThat(y.getInputStream().read()).isEqualTo(42);
        }
    }

    private static Optional<Socket> open(int local, int remote) {
        try {
            return TcpPuncher.simultaneousOpen(local, at(remote), Duration.ofSeconds(15));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void whenNobodyEverListensTheResultIsEmptyAfterTheTime() throws Exception {
        Optional<Socket> result = TcpPuncher.simultaneousOpen(freePort(), at(freePort()), Duration.ofMillis(600));
        assertThat(result).isEmpty();
    }
}
