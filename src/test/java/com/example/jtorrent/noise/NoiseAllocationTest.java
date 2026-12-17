package com.example.jtorrent.noise;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a transfer over a Noise channel allocates for each byte of payload, summed over the thread that writes and the
 * thread that reads. Every allocation is garbage the collector has to find, and on a download that is the CPU the
 * encryption does not need to spend. The budget is under two bytes per payload byte for the whole way through the channel
 * (before: the record, its copy, the cipher's output and the buffers of the stream added up to about eight on the write
 * side and three on the read side).
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class NoiseAllocationTest {

    private static final int BLOCK = 16 * 1024 + 13; // a PIECE message of a 16 KiB block, with its framing
    private static final int MESSAGES = 1500;

    @TempDir
    Path tempDir;

    private static long allocated(long threadId) {
        com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        return bean.getThreadAllocatedBytes(threadId);
    }

    @Test
    void aTransferThroughTheChannelAllocatesLessThanTwoBytesForEachPayloadByte() throws Exception {
        NodeIdentity sender = new IdentityStore(tempDir.resolve("sender")).loadOrCreate();
        NodeIdentity recipient = new IdentityStore(tempDir.resolve("recipient")).loadOrCreate();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket client = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
            Socket accepted = server.accept();
            CompletableFuture<NoiseChannel.Channel> responder = CompletableFuture.supplyAsync(() -> {
                try {
                    DataInputStream in = new DataInputStream(accepted.getInputStream());
                    byte[] first = new byte[4];
                    in.readFully(first);
                    return NoiseChannel.respond(in, accepted.getOutputStream(), first, sender,
                            NoiseChannel.Options.defaults());
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            NoiseChannel.Channel writing = NoiseChannel.initiate(client.getInputStream(), client.getOutputStream(),
                    recipient, sender.nodeId(), NoiseChannel.Options.defaults());
            NoiseChannel.Channel reading = responder.get(10, TimeUnit.SECONDS);

            byte[] block = new byte[BLOCK];
            Arrays.fill(block, (byte) 7);
            long[] writerAllocated = new long[2];
            Thread writer = Thread.ofPlatform().start(() -> {
                try {
                    for (int i = 0; i < 50; i++) { // warm up: class loading and the provider's own set-up are not measured
                        writing.out().write(block);
                        writing.out().flush();
                    }
                    writerAllocated[0] = allocated(Thread.currentThread().threadId());
                    for (int i = 0; i < MESSAGES; i++) {
                        writing.out().write(block);
                        writing.out().flush();
                    }
                    writerAllocated[1] = allocated(Thread.currentThread().threadId());
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            InputStream in = reading.in();
            byte[] sink = new byte[BLOCK];
            DataInputStream data = new DataInputStream(in);
            for (int i = 0; i < 50; i++) {
                data.readFully(sink);
            }
            long before = allocated(Thread.currentThread().threadId());
            for (int i = 0; i < MESSAGES; i++) {
                data.readFully(sink);
            }
            long readerAllocated = allocated(Thread.currentThread().threadId()) - before;
            writer.join(20_000);

            double payload = (double) MESSAGES * BLOCK;
            double write = (writerAllocated[1] - writerAllocated[0]) / payload;
            double read = readerAllocated / payload;
            System.out.printf("noise channel: %.2f bytes allocated per payload byte writing, %.2f reading, %.2f together%n",
                    write, read, write + read);
            assertThat(write + read).as("bytes allocated per payload byte, both sides").isLessThan(2.0);
            client.close();
            accepted.close();
        }
    }
}
