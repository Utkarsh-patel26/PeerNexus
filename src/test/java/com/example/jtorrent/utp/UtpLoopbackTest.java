package com.example.jtorrent.utp;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.core.PeriodicRunner;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** uTP over real UDP sockets on loopback: large transfers arrive byte for byte, also over a lossy, reordering link. */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class UtpLoopbackTest {

    private final List<AutoCloseable> open = new ArrayList<>();

    @AfterEach
    void closeAll() throws Exception {
        for (AutoCloseable c : open) {
            c.close();
        }
    }

    /** Write {@code size} bytes of a seeded stream, then a FIN (half close); returns their SHA-256. */
    private static CompletableFuture<String> writeAsync(UtpSocket socket, long size, long seed) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                OutputStream out = socket.getOutputStream();
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                Random random = new Random(seed);
                byte[] chunk = new byte[64 * 1024];
                for (long written = 0; written < size; written += chunk.length) {
                    int n = (int) Math.min(chunk.length, size - written);
                    random.nextBytes(chunk);
                    out.write(chunk, 0, n);
                    sha.update(chunk, 0, n);
                }
                out.flush();
                socket.shutdownOutput();
                return HexFormat.of().formatHex(sha.digest());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** Read to the end of the stream; returns the SHA-256 and the byte count. */
    private static String readAll(InputStream in, long[] count) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = in.read(buffer)) >= 0) {
            sha.update(buffer, 0, n);
            count[0] += n;
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    @Test
    void sixtyFourMegabytesArriveByteForByteOverLoopback() throws Exception {
        UdpPort a = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        UdpPort b = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        open.add(a);
        open.add(b);
        BlockingQueue<UtpSocket> accepted = new LinkedBlockingQueue<>();
        b.utp().onAccept(accepted::add);

        UtpSocket client = a.utp().newSocket();
        client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), b.localPort()), 5_000);
        UtpSocket server = accepted.poll(5, TimeUnit.SECONDS);
        assertThat(server).isNotNull();
        server.setSoTimeout(30_000);

        long size = 64L << 20;
        CompletableFuture<String> sent = writeAsync(client, size, 64);
        long[] count = new long[1];
        String received = readAll(server.getInputStream(), count);

        assertThat(count[0]).isEqualTo(size);
        assertThat(received).isEqualTo(sent.get(60, TimeUnit.SECONDS));
    }

    /** Two multiplexers joined by UDP sockets whose sends drop and reorder datagrams from a seeded generator. */
    private static final class LossyLink implements AutoCloseable {
        final DatagramSocket socketA;
        final DatagramSocket socketB;
        final UtpMultiplexer a;
        final UtpMultiplexer b;
        final Random random;
        final double loss;
        final double reorder;
        int dropped;
        int reordered;
        private byte[] heldData;
        private InetSocketAddress heldTo;
        private DatagramSocket heldFrom;
        private volatile boolean closed;

        LossyLink(long seed, double loss, double reorder) throws IOException {
            this.random = new Random(seed);
            this.loss = loss;
            this.reorder = reorder;
            socketA = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            socketB = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            socketA.setReceiveBufferSize(4 << 20);
            socketB.setReceiveBufferSize(4 << 20);
            a = new UtpMultiplexer((data, to) -> send(socketA, data, to), () -> System.nanoTime() / 1000,
                    PeriodicRunner.system(), new Random(seed + 1));
            b = new UtpMultiplexer((data, to) -> send(socketB, data, to), () -> System.nanoTime() / 1000,
                    PeriodicRunner.system(), new Random(seed + 2));
            reader(socketA, a);
            reader(socketB, b);
        }

        private synchronized void send(DatagramSocket from, byte[] data, InetSocketAddress to) throws IOException {
            if (random.nextDouble() < loss) {
                dropped++;
                return;
            }
            if (heldData == null && random.nextDouble() < reorder) {
                // keep this one back and send it after the next datagram
                heldData = data;
                heldTo = to;
                heldFrom = from;
                reordered++;
                return;
            }
            from.send(new DatagramPacket(data, data.length, to));
            if (heldData != null) {
                heldFrom.send(new DatagramPacket(heldData, heldData.length, heldTo));
                heldData = null;
            }
        }

        private void reader(DatagramSocket socket, UtpMultiplexer mux) {
            Thread t = new Thread(() -> {
                byte[] buffer = new byte[65_535];
                while (!closed) {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    try {
                        socket.receive(packet);
                    } catch (IOException e) {
                        return;
                    }
                    mux.offer(buffer, packet.getLength(),
                            new InetSocketAddress(packet.getAddress(), packet.getPort()));
                }
            }, "lossy-link-reader");
            t.setDaemon(true);
            t.start();
        }

        InetSocketAddress addressOfB() {
            return new InetSocketAddress(InetAddress.getLoopbackAddress(), socketB.getLocalPort());
        }

        @Override
        public void close() {
            closed = true;
            a.close();
            b.close();
            socketA.close();
            socketB.close();
        }
    }

    @Test
    void aLinkThatLosesFivePercentAndReordersStillDeliversEveryByteInOrder() throws Exception {
        LossyLink link = new LossyLink(2029, 0.05, 0.05);
        open.add(link);
        BlockingQueue<UtpSocket> accepted = new LinkedBlockingQueue<>();
        link.b.onAccept(accepted::add);

        UtpSocket client = link.a.newSocket();
        client.connect(link.addressOfB(), 30_000);
        UtpSocket server = accepted.poll(30, TimeUnit.SECONDS);
        assertThat(server).isNotNull();
        server.setSoTimeout(60_000);

        long size = 4L << 20;
        CompletableFuture<String> sent = writeAsync(client, size, 5);
        long[] count = new long[1];
        String received = readAll(server.getInputStream(), count);

        assertThat(count[0]).isEqualTo(size);
        assertThat(received).isEqualTo(sent.get(60, TimeUnit.SECONDS));
        synchronized (link) {
            assertThat(link.dropped).as("datagrams lost").isGreaterThan(50);
            assertThat(link.reordered).as("datagrams reordered").isGreaterThan(50);
        }
    }

    @Test
    void bothDirectionsCarryDataAtOnce() throws Exception {
        UdpPort a = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        UdpPort b = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        open.add(a);
        open.add(b);
        BlockingQueue<UtpSocket> accepted = new LinkedBlockingQueue<>();
        b.utp().onAccept(accepted::add);
        UtpSocket client = a.utp().newSocket();
        client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), b.localPort()), 5_000);
        UtpSocket server = accepted.poll(5, TimeUnit.SECONDS);

        CompletableFuture<String> up = writeAsync(client, 3L << 20, 1);
        CompletableFuture<String> down = writeAsync(server, 3L << 20, 2);
        long[] upCount = new long[1];
        long[] downCount = new long[1];
        CompletableFuture<String> readUp = CompletableFuture.supplyAsync(() -> {
            try {
                return readAll(server.getInputStream(), upCount);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        String readDown = readAll(client.getInputStream(), downCount);

        assertThat(readUp.get(120, TimeUnit.SECONDS)).isEqualTo(up.get(120, TimeUnit.SECONDS));
        assertThat(readDown).isEqualTo(down.get(120, TimeUnit.SECONDS));
    }
}
