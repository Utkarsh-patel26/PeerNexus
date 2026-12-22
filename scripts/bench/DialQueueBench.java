package com.example.jtorrent.core;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Measures a full drain of a candidate queue and prints a digest of its dial order. */
public final class DialQueueBench {

    private DialQueueBench() {
    }

    public static void main(String[] args) throws Exception {
        InetAddress local = InetAddress.getByName("198.51.100.7");
        int count = args.length == 0 ? 2000 : Integer.parseInt(args[0]);
        if (count < 1 || count > 2000) {
            throw new IllegalArgumentException("Choose a candidate count from 1 to 2000");
        }
        InetSocketAddress[] candidates = new InetSocketAddress[count];
        for (int i = 0; i < candidates.length; i++) {
            byte[] address = {(byte) 203, 0, (byte) (i >>> 8), (byte) i};
            candidates[i] = new InetSocketAddress(InetAddress.getByAddress(address), 6881 + i % 7);
        }
        ThreadMXBean allocation = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();
        System.out.println("trial,candidates,nanos,allocated_bytes,order_sha256");
        for (int trial = -3; trial < 7; trial++) {
            InetSocketAddress[] order = new InetSocketAddress[count];
            long allocatedBefore = allocation.getThreadAllocatedBytes(thread);
            long start = System.nanoTime();
            DialQueue queue = new DialQueue(() -> local, () -> 6881);
            for (InetSocketAddress candidate : candidates) {
                if (!queue.offer(candidate, count)) {
                    throw new IllegalStateException("Candidate rejected");
                }
            }
            for (int i = 0; i < count; i++) {
                order[i] = queue.poll();
            }
            long elapsed = System.nanoTime() - start;
            long allocated = allocation.getThreadAllocatedBytes(thread) - allocatedBefore;
            if (!queue.isEmpty()) {
                throw new IllegalStateException("Candidates left in queue");
            }
            if (trial >= 0) {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                ByteBuffer entry = ByteBuffer.allocate(8);
                for (InetSocketAddress endpoint : order) {
                    entry.clear();
                    entry.put(endpoint.getAddress().getAddress()).putInt(endpoint.getPort());
                    digest.update(entry.array());
                }
                System.out.printf("%d,%d,%d,%d,%s%n", trial + 1, count, elapsed, allocated,
                    HexFormat.of().formatHex(digest.digest()));
            }
        }
    }
}
