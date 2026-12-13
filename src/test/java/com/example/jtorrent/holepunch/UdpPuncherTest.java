package com.example.jtorrent.holepunch;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.utp.UdpPort;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class UdpPuncherTest {

    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

    private static List<Candidate> at(UdpPort port) {
        return List.of(new Candidate(new InetSocketAddress(LOOPBACK, port.localPort()), Candidate.Kind.HOST));
    }

    @Test
    void aProbeCarryingAnotherExchangesNonceIsNeitherAnsweredNorTakenForTheOtherNode() throws Exception {
        try (UdpPort mine = UdpPort.bind(new InetSocketAddress(LOOPBACK, 0));
                UdpPort stranger = UdpPort.bind(new InetSocketAddress(LOOPBACK, 0))) {
            byte[] nonce = {1, 1, 1, 1, 1, 1, 1, 1};
            byte[] other = {2, 2, 2, 2, 2, 2, 2, 2};
            java.util.concurrent.atomic.AtomicInteger answers = new java.util.concurrent.atomic.AtomicInteger();
            stranger.onMagic(UdpPuncher.MAGIC, (data, from) -> {
                if (data[4] == UdpPuncher.ACK) {
                    answers.incrementAndGet();
                }
            });
            // the stranger sends probes with the wrong nonce for the whole time the punch runs
            java.util.concurrent.ScheduledExecutorService sender =
                    java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
            byte[] probe = ByteBuffer.allocate(13).put(UdpPuncher.MAGIC).put((byte) UdpPuncher.PROBE).put(other).array();
            sender.scheduleAtFixedRate(() -> {
                try {
                    stranger.send(probe, new InetSocketAddress(LOOPBACK, mine.localPort()));
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }, 0, 50, java.util.concurrent.TimeUnit.MILLISECONDS);

            Optional<InetSocketAddress> heard = new UdpPuncher(mine).punch(at(stranger), nonce,
                    Duration.ofMillis(1200));

            sender.shutdownNow();
            assertThat(heard).as("a probe for another exchange is not the node we wait for").isEmpty();
            assertThat(answers.get()).as("and it is not answered").isZero();
        }
    }

    @Test
    void probesWithTheRightNonceMakeBothSidesHearEachOtherAtTheAddressTheyCameFrom() throws Exception {
        try (UdpPort a = UdpPort.bind(new InetSocketAddress(LOOPBACK, 0));
                UdpPort b = UdpPort.bind(new InetSocketAddress(LOOPBACK, 0))) {
            byte[] nonce = {5, 4, 3, 2, 1, 0, 9, 8};
            java.util.concurrent.CompletableFuture<Optional<InetSocketAddress>> other =
                    java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                        try {
                            return new UdpPuncher(b).punch(at(a), nonce, Duration.ofSeconds(5));
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    });

            Optional<InetSocketAddress> fromA = new UdpPuncher(a).punch(at(b), nonce, Duration.ofSeconds(5));

            assertThat(fromA).contains(new InetSocketAddress(LOOPBACK, b.localPort()));
            assertThat(other.get(10, java.util.concurrent.TimeUnit.SECONDS))
                    .contains(new InetSocketAddress(LOOPBACK, a.localPort()));
        }
    }
}
