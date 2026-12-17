package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Receiving a piece message allocates the array that holds the block and little else: the block is read into its own
 * array once, not into a message buffer and then copied.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ReceiveAllocationTest {

    private static final byte[] HASH = new byte[20];
    private static final int BLOCK = 16384;
    private static final int MESSAGES = 1500;

    private static long allocatedByThisThread() {
        com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        return bean.getThreadAllocatedBytes(Thread.currentThread().threadId());
    }

    @Test
    void aReceivedBlockIsAllocatedOnceNotOnceForTheMessageBufferAndAgainForThePayload() throws Exception {
        double perByte = measure(false);
        assertThat(perByte).as("bytes allocated per received payload byte").isLessThan(1.2);
    }

    @Test
    void aBlockThatIsGivenBackWhenItsBytesAreWrittenIsNotAllocatedAgain() throws Exception {
        double perByte = measure(true);
        assertThat(perByte).as("bytes allocated per received payload byte when each frame is given back").isLessThan(0.15);
    }

    private double measure(boolean giveBack) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CompletableFuture<PeerConnection> accepted = CompletableFuture.supplyAsync(() -> {
                try {
                    Socket socket = server.accept();
                    PeerConnection c = new PeerConnection(HASH, "-PN0100-receiverrecv".getBytes());
                    c.accept(socket, 20_000);
                    c.handshake();
                    return c;
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            PeerConnection sender = new PeerConnection(HASH, "-PN0100-sendersender".getBytes());
            sender.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()), 5_000);
            sender.handshake();
            PeerConnection receiver = accepted.get(10, TimeUnit.SECONDS);
            byte[] block = new byte[BLOCK];
            Arrays.fill(block, (byte) 7);
            Message message = Message.piece(3, 0, block);
            CompletableFuture<Void> sending = CompletableFuture.runAsync(() -> {
                try {
                    for (int i = 0; i < MESSAGES; i++) {
                        sender.send(message);
                    }
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });

            receiver.receive(); // warm up: class loading and the like are not what is measured
            long before = allocatedByThisThread();
            long payload = 0;
            for (int i = 1; i < MESSAGES; i++) {
                Message received = receiver.receive();
                assertThat(received.type()).isEqualTo(Message.PIECE);
                payload += BLOCK;
                if (giveBack) {
                    received.release();
                }
            }
            long allocated = allocatedByThisThread() - before;
            sending.get(20, TimeUnit.SECONDS);

            double perByte = (double) allocated / payload;
            System.out.printf("receive path (frames given back: %b): %.2f bytes allocated per payload byte%n", giveBack, perByte);
            return perByte;
        }
    }
}
