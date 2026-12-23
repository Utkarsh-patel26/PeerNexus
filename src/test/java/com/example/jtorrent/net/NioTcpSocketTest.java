package com.example.jtorrent.net;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A TCP socket that is read into direct buffers keeps what a socket has: the timeout, the streams, the close. */
@Timeout(30)
class NioTcpSocketTest {

    private ServerSocket server;
    private NioTcpSocket client;
    private Socket accepted;

    @BeforeEach
    void connect() throws Exception {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        CompletableFuture<Socket> accept = CompletableFuture.supplyAsync(() -> {
            try {
                return server.accept();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        client = new NioTcpSocket();
        client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()), 5000);
        accepted = accept.get(5, TimeUnit.SECONDS);
        client.setSoTimeout(5000);
    }

    @AfterEach
    void close() throws Exception {
        client.close();
        accepted.close();
        server.close();
    }

    @Test
    void bytesComeStraightIntoADirectBuffer() throws Exception {
        byte[] data = new byte[16393];
        new java.util.Random(7).nextBytes(data);
        accepted.getOutputStream().write(data);
        accepted.getOutputStream().flush();

        ByteBuffer buffer = ByteBuffer.allocateDirect(data.length);
        while (buffer.hasRemaining()) {
            assertThat(client.readDirect(buffer)).isPositive();
        }
        buffer.flip();
        byte[] got = new byte[data.length];
        buffer.get(got);
        assertThat(got).isEqualTo(data);
    }

    @Test
    void theStreamsReadAndWriteLikeThoseOfASocket() throws Exception {
        OutputStream out = client.getOutputStream();
        out.write(new byte[] {1, 2, 3, 4, 5}, 1, 3);
        out.flush();
        InputStream theirs = accepted.getInputStream();
        assertThat(theirs.readNBytes(3)).containsExactly(2, 3, 4);

        accepted.getOutputStream().write(new byte[] {9, 8, 7});
        InputStream in = client.getInputStream();
        assertThat(in.read()).isEqualTo(9);
        byte[] rest = new byte[2];
        assertThat(in.readNBytes(rest, 0, 2)).isEqualTo(2);
        assertThat(rest).containsExactly(8, 7);
    }

    @Test
    void aReadThatGetsNothingTimesOutAndTheSocketGoesOn() throws Exception {
        client.setSoTimeout(300);
        long start = System.nanoTime();
        assertThatThrownBy(() -> client.getInputStream().read()).isInstanceOf(SocketTimeoutException.class);
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isBetween(250L, 3000L);
        assertThatThrownBy(() -> client.readDirect(ByteBuffer.allocateDirect(10))).isInstanceOf(SocketTimeoutException.class);

        accepted.getOutputStream().write(42);
        assertThat(client.getInputStream().read()).isEqualTo(42);
    }

    @Test
    void theEndOfTheStreamIsMinusOne() throws Exception {
        accepted.close();
        assertThat(client.getInputStream().read()).isEqualTo(-1);
        assertThat(client.readDirect(ByteBuffer.allocateDirect(8))).isEqualTo(-1);
    }

    @Test
    void closingWakesAReaderThatWaits() throws Exception {
        client.setSoTimeout(0); // wait for ever
        CompletableFuture<Throwable> reader = CompletableFuture.supplyAsync(() -> {
            try {
                client.getInputStream().read();
                return null;
            } catch (Throwable e) {
                return e;
            }
        });
        await().pollDelay(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).until(() -> !reader.isDone());
        client.close();
        assertThat(reader.get(5, TimeUnit.SECONDS)).isInstanceOf(SocketException.class);
        assertThat(client.isClosed()).isTrue();
    }

    @Test
    void anInterruptEndsAWriteTheOtherSideDoesNotRead() throws Exception {
        CompletableFuture<Throwable> outcome = new CompletableFuture<>();
        Thread writer = Thread.ofVirtual().start(() -> {
            try {
                client.getOutputStream().write(new byte[64 * 1024 * 1024]);
                outcome.complete(null);
            } catch (Throwable e) {
                outcome.complete(e);
            }
        });
        assertThat(accepted.getInputStream().read()).isZero(); // it is under way, and more than the buffers hold
        writer.interrupt();
        assertThat(outcome.get(5, TimeUnit.SECONDS)).isInstanceOf(java.io.InterruptedIOException.class);
        assertThat(client.isClosed()).isTrue();
    }

    @Test
    void severalMegabytesPassWhileTheOtherSideReadsSlowly() throws Exception {
        byte[] data = new byte[8 * 1024 * 1024];
        new java.util.Random(3).nextBytes(data);
        CompletableFuture<Void> writer = CompletableFuture.runAsync(() -> {
            try {
                client.getOutputStream().write(data); // more than the socket buffers hold: the write has to wait
                client.getOutputStream().flush();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        byte[] got = new byte[data.length];
        InputStream in = accepted.getInputStream();
        int read = 0;
        while (read < got.length) {
            if (read == 0) {
                // let the writer fill the buffers and wait
                await().pollDelay(Duration.ofMillis(400)).atMost(Duration.ofSeconds(5)).until(() -> !writer.isDone());
            }
            int n = in.read(got, read, Math.min(65536, got.length - read));
            assertThat(n).isPositive();
            read += n;
        }
        writer.get(10, TimeUnit.SECONDS);
        assertThat(got).isEqualTo(data);
    }

    @Test
    void writesFromSeveralThreadsDoNotInterleave() throws Exception {
        int threads = 4;
        int each = 200;
        CompletableFuture<?>[] writers = new CompletableFuture<?>[threads];
        for (int t = 0; t < threads; t++) {
            byte value = (byte) (t + 1);
            writers[t] = CompletableFuture.runAsync(() -> {
                try {
                    byte[] chunk = new byte[1000];
                    java.util.Arrays.fill(chunk, value);
                    for (int i = 0; i < each; i++) {
                        client.getOutputStream().write(chunk);
                    }
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
        }
        InputStream in = accepted.getInputStream();
        byte[] block = new byte[1000];
        for (int i = 0; i < threads * each; i++) {
            assertThat(in.readNBytes(block, 0, block.length)).isEqualTo(block.length);
            for (byte b : block) {
                assertThat(b).as("a chunk of one writer, whole").isEqualTo(block[0]);
            }
        }
        CompletableFuture.allOf(writers).get(10, TimeUnit.SECONDS);
    }

    @Test
    void addressesAreThoseOfTheConnection() {
        assertThat(client.isConnected()).isTrue();
        assertThat(client.getRemoteSocketAddress()).isEqualTo(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()));
        assertThat(client.getPort()).isEqualTo(server.getLocalPort());
        assertThat(client.getInetAddress()).isEqualTo(InetAddress.getLoopbackAddress());
        assertThat(client.getLocalPort()).isEqualTo(accepted.getPort());
    }

    @Test
    void aConnectionThatIsRefusedFailsLikeASocketsDoes() throws Exception {
        int port;
        try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = free.getLocalPort();
        }
        NioTcpSocket refused = new NioTcpSocket();
        assertThatThrownBy(() -> refused.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2000))
            .isInstanceOf(java.net.ConnectException.class);
        refused.close();
    }

    /** A read takes a little more than was asked for; whoever reads next, by stream or into a buffer, gets it in order. */
    @Test
    void whatWasReadAheadIsNotLostBetweenTheTwoWaysOfReading() throws Exception {
        byte[] data = new byte[100_000];
        new java.util.Random(11).nextBytes(data);
        CompletableFuture<Void> sender = CompletableFuture.runAsync(() -> {
            try {
                accepted.getOutputStream().write(data);
                accepted.shutdownOutput();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        InputStream in = client.getInputStream();
        java.io.ByteArrayOutputStream got = new java.io.ByteArrayOutputStream();
        ByteBuffer buffer = ByteBuffer.allocateDirect(16393);
        for (int round = 0; got.size() < data.length; round++) {
            byte[] some = in.readNBytes(round % 3 == 0 ? 4 : 5000);
            got.writeBytes(some);
            buffer.clear().limit(1 + round * 977 % 16393);
            int n = got.size() < data.length ? client.readDirect(buffer) : 0;
            byte[] direct = new byte[Math.max(n, 0)];
            buffer.flip().get(direct);
            got.writeBytes(direct);
        }
        sender.get(5, TimeUnit.SECONDS);
        assertThat(got.toByteArray()).isEqualTo(data);
        assertThat(in.read()).isEqualTo(-1);
    }
}
