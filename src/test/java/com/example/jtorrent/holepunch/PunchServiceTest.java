package com.example.jtorrent.holepunch;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.utp.UdpPort;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Two nodes on loopback, each with its own UDP port, coordinate over an in-memory relay session and connect. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PunchServiceTest {

    private static final class End implements PunchCoordinator.Channel {
        final BlockingQueue<byte[]> in = new ArrayBlockingQueue<>(16);
        End other;

        @Override
        public void send(byte[] data) {
            other.in.add(data);
        }

        @Override
        public byte[] receive(Duration timeout) throws java.io.IOException {
            try {
                return in.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                throw new java.io.IOException(e);
            }
        }
    }

    private static List<Candidate> loopback(UdpPort port) {
        return List.of(new Candidate(new InetSocketAddress(InetAddress.getLoopbackAddress(), port.localPort()),
                Candidate.Kind.HOST));
    }

    @RepeatedTest(25)
    void aUdpPunchOverTheRelayYieldsAUtpConnectionThatCarriesBytesBothWays() throws Exception {
        try (UdpPort portA = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                UdpPort portB = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
            PunchService a = new PunchService(() -> portA, () -> 1, () -> loopback(portA), System::nanoTime,
                    new Random(1), Duration.ofSeconds(8));
            PunchService b = new PunchService(() -> portB, () -> 1, () -> loopback(portB), System::nanoTime,
                    new Random(2), Duration.ofSeconds(8));
            portA.utp().onAccept(s -> a.offerInbound(s));
            portB.utp().onAccept(s -> b.offerInbound(s));
            End relayA = new End();
            End relayB = new End();
            relayA.other = relayB;
            relayB.other = relayA;

            CompletableFuture<Optional<Socket>> asked = CompletableFuture.supplyAsync(() -> {
                try {
                    return b.respond(relayB, Duration.ofSeconds(5));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            Optional<Socket> mine = a.initiate(relayA, Duration.ofSeconds(5));
            Optional<Socket> theirs = asked.get(20, TimeUnit.SECONDS);

            assertThat(mine).isPresent();
            assertThat(theirs).isPresent();
            try (Socket s1 = mine.get(); Socket s2 = theirs.get()) {
                OutputStream out = s1.getOutputStream();
                out.write("hello through the hole".getBytes());
                out.flush();
                InputStream in = s2.getInputStream();
                // bounded, and the failure says what both ends looked like: a blocked read would only show the
                // 60 s timeout of the class
                CompletableFuture<byte[]> read = CompletableFuture.supplyAsync(() -> {
                    try {
                        return in.readNBytes(22);
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                });
                byte[] got;
                try {
                    got = read.get(15, TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    throw new AssertionError("no bytes arrived in 15 s; writer " + s1 + ", reader " + s2
                            + ", portA connections " + portA.utp().connectionCount() + ", portB "
                            + portB.utp().connectionCount(), e);
                }
                assertThat(new String(got)).isEqualTo("hello through the hole");
            }
            a.close();
            b.close();
        }
    }

    @Test
    void withNothingToReachBothPathsFailAndTheResultIsEmptyNotAnError() throws Exception {
        try (UdpPort portA = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
            // the other node's only address is a port nobody listens on
            List<Candidate> nowhere = List.of(new Candidate(new InetSocketAddress(InetAddress.getLoopbackAddress(), 9),
                    Candidate.Kind.HOST));
            PunchService a = new PunchService(() -> portA, () -> 1, () -> loopback(portA), System::nanoTime,
                    new Random(1), Duration.ofSeconds(1));
            End relayA = new End();
            End relayB = new End();
            relayA.other = relayB;
            relayB.other = relayA;
            CompletableFuture.runAsync(() -> {
                try {
                    new PunchCoordinator(relayB, System::nanoTime, (m, t) -> t.run(), () -> nowhere,
                            new Random(5)).respond(Duration.ofSeconds(5), g -> { });
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });

            Optional<Socket> result = a.initiate(relayA, Duration.ofSeconds(5));

            assertThat(result).isEmpty();
            a.close();
        }
    }
}
