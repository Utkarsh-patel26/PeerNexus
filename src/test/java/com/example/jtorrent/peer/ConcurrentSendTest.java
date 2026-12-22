package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.scheduler.BandwidthLimiter;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * An upload thread sends pieces in the chunks the bandwidth limiter allows while other threads send HAVEs: every
 * message must still arrive whole (interleaved bytes corrupt pieces, and over an encrypted stream everything after).
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ConcurrentSendTest {

    private static final byte[] HASH = new byte[20];
    private static final int PIECES = 200;
    private static final int HAVES = 2000;

    /** Grants at most 700 bytes at a time, so a 16 KiB piece goes out in many writes. */
    private static final class SmallChunks extends BandwidthLimiter {
        SmallChunks() {
            super(0, 0);
        }

        @Override
        public long acquireUpload(String scope, long max) {
            Thread.yield();
            return Math.min(max, 700);
        }
    }

    @Test
    void piecesSentInChunksAndHavesFromAnotherThreadArriveWhole() throws Exception {
        try (var workers = Executors.newFixedThreadPool(2);
                ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                var sender = new PeerConnection(HASH, "-PN0100-sendersender".getBytes())) {
            CompletableFuture<PeerConnection> accepted = CompletableFuture.supplyAsync(() -> {
                var receiver = new PeerConnection(HASH, "-PN0100-receiverrecv".getBytes());
                try {
                    Socket socket = server.accept();
                    receiver.accept(socket, 20_000);
                    receiver.handshake();
                    return receiver;
                } catch (IOException e) {
                    receiver.close();
                    throw new java.io.UncheckedIOException(e);
                }
            }, workers);
            sender.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()), 5_000);
            sender.handshake();
            sender.setBandwidthLimiter(new SmallChunks(), "t");
            try (PeerConnection receiver = accepted.get(10, TimeUnit.SECONDS)) {
                CompletableFuture<Void> pieces = CompletableFuture.runAsync(() -> {
                    for (int i = 0; i < PIECES; i++) {
                        byte[] block = new byte[16384];
                        Arrays.fill(block, (byte) i);
                        send(sender, Message.piece(i, 0, block));
                    }
                }, workers);
                CompletableFuture<Void> haves = CompletableFuture.runAsync(() -> {
                    for (int i = 0; i < HAVES; i++) {
                        send(sender, Message.have(i));
                    }
                }, workers);

                int piecesSeen = 0;
                int havesSeen = 0;
                while (piecesSeen < PIECES || havesSeen < HAVES) {
                    Message m = receiver.receive();
                    assertThat(m).as("frame after %d pieces and %d HAVEs", piecesSeen, havesSeen).isNotNull();
                    try {
                        if (m.type() == Message.PIECE) {
                            ByteBuffer payload = ByteBuffer.wrap(m.payload());
                            int index = payload.getInt();
                            payload.getInt();
                            byte[] block = new byte[payload.remaining()];
                            payload.get(block);
                            byte[] expected = new byte[16384];
                            Arrays.fill(expected, (byte) index);
                            assertThat(block).as("piece %d", index).isEqualTo(expected);
                            piecesSeen++;
                        } else {
                            assertThat(m.type()).isEqualTo(Message.HAVE);
                            havesSeen++;
                        }
                    } finally {
                        m.release();
                    }
                }
                pieces.get(10, TimeUnit.SECONDS);
                haves.get(10, TimeUnit.SECONDS);
                assertThat(piecesSeen).isEqualTo(PIECES);
                assertThat(havesSeen).isEqualTo(HAVES);
            }
        }
    }

    private static void send(PeerConnection c, Message m) {
        try {
            c.send(m);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
