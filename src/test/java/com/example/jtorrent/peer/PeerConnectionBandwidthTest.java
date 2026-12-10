package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.scheduler.BandwidthLimiter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The limiter is applied on the real wire path: a connection moving 1000 KB under a 100 KB/s cap has to wait about ten
 * <em>simulated</em> seconds (the sleeper advances the injected clock, so the test itself takes milliseconds).
 */
@Timeout(60)
class PeerConnectionBandwidthTest {

    private static final int KB = 1024;
    private static final int BLOCKS = 62; // 62 x 16 KB = 992 KB of payload plus framing

    private final AtomicLong now = new AtomicLong(1_000_000);

    private BandwidthLimiter limiter(long up, long down) {
        return new BandwidthLimiter(up, down, now::get, millis -> now.addAndGet(millis));
    }

    /** A connected, handshaken pair: {@code [0]} dialled, {@code [1]} accepted. */
    private PeerConnection[] pair() throws Exception {
        byte[] infoHash = new byte[20];
        infoHash[0] = 7;
        byte[] idA = new byte[20];
        byte[] idB = new byte[20];
        idA[0] = 'A';
        idB[0] = 'B';
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            PeerConnection dialler = new PeerConnection(infoHash, idA);
            PeerConnection acceptor = new PeerConnection(infoHash, idB);
            CompletableFuture<Void> accepting = CompletableFuture.runAsync(() -> {
                try {
                    Socket socket = server.accept();
                    acceptor.accept(socket, 20_000);
                    acceptor.handshake();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            dialler.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()),
                    5_000);
            dialler.handshake();
            accepting.get(10, TimeUnit.SECONDS);
            return new PeerConnection[] {dialler, acceptor};
        }
    }

    private static Message block() {
        return new Message(Message.PIECE, new byte[16 * KB]);
    }

    @Test
    void theDownloadCapSlowsReadsFromAPeer() throws Exception {
        PeerConnection[] peers = pair();
        try {
            peers[1].setBandwidthLimiter(limiter(0, 100 * KB), "torrent");
            CompletableFuture<Void> sending = CompletableFuture.runAsync(() -> {
                try {
                    for (int i = 0; i < BLOCKS; i++) {
                        peers[0].send(block());
                    }
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            long start = now.get();

            int received = 0;
            while (received < BLOCKS) {
                if (peers[1].receive() != null) {
                    received++;
                }
            }
            sending.get(10, TimeUnit.SECONDS);

            assertThat(now.get() - start).as("simulated milliseconds to read ~1000 KB at 100 KB/s")
                    .isBetween(9_000L, 10_500L);
        } finally {
            peers[0].close();
            peers[1].close();
        }
    }

    @Test
    void theUploadCapSlowsWritesToAPeer() throws Exception {
        PeerConnection[] peers = pair();
        try {
            peers[0].setBandwidthLimiter(limiter(100 * KB, 0), "torrent");
            CompletableFuture<Integer> receiving = CompletableFuture.supplyAsync(() -> {
                try {
                    int received = 0;
                    while (received < BLOCKS) {
                        if (peers[1].receive() != null) {
                            received++;
                        }
                    }
                    return received;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            long start = now.get();

            for (int i = 0; i < BLOCKS; i++) {
                peers[0].send(block());
            }

            assertThat(now.get() - start).as("simulated milliseconds to write ~1000 KB at 100 KB/s")
                    .isBetween(9_000L, 10_500L);
            assertThat(receiving.get(10, TimeUnit.SECONDS)).isEqualTo(BLOCKS);
        } finally {
            peers[0].close();
            peers[1].close();
        }
    }

    @Test
    void withoutALimiterNoSimulatedTimePasses() throws Exception {
        PeerConnection[] peers = pair();
        try {
            peers[1].setBandwidthLimiter(limiter(0, 0), "torrent");
            peers[0].send(block());
            long start = now.get();

            assertThat(peers[1].receive()).isNotNull();

            assertThat(now.get()).isEqualTo(start);
        } finally {
            peers[0].close();
            peers[1].close();
        }
    }
}
