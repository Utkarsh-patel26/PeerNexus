package com.example.jtorrent.dht;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** A deterministic iterative lookup over a chain of simulated routing tables, without network I/O. */
public final class DhtLookupBench {

    private static final int BASE_PORT = 20_000;

    private DhtLookupBench() {
    }

    public static void main(String[] args) throws java.net.UnknownHostException {
        int count = args.length == 0 ? 512 : Integer.parseInt(args[0]);
        if (count < IterativeLookup.K || count > 2000) {
            throw new IllegalArgumentException("Choose a table count from " + IterativeLookup.K + " to 2000");
        }
        byte[] peerIp = {127, 0, 0, 1};
        InetAddress loopback = InetAddress.getByAddress(peerIp);
        List<Contact> nodes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            byte[] id = new byte[20];
            ByteBuffer.wrap(id).putInt(16, count - i);
            nodes.add(new Contact(id, new InetSocketAddress(loopback, BASE_PORT + i)));
        }
        List<Map<String, Object>> replies = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            byte[] peer = ByteBuffer.allocate(6).put(peerIp).putShort((short) (BASE_PORT + i)).array();
            List<Contact> nearest = nodes.subList(i + 1, Math.min(count, i + 9));
            replies.add(Map.of("nodes", CompactNodes.encode4(nearest), "values", List.of(peer, peer)));
        }
        ThreadMXBean allocation = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();
        byte[] own = new byte[20];
        own[0] = 1;
        byte[] target = new byte[20];
        System.out.println("trial,nodes,nanos,allocated_bytes,requests,peers,nearest_port");
        for (int trial = -3; trial < 7; trial++) {
            int[] requests = {0};
            long allocatedBefore = allocation.getThreadAllocatedBytes(thread);
            long start = System.nanoTime();
            IterativeLookup.Result result = IterativeLookup.run(own, target, true, List.of(nodes.getFirst()),
                (to, method, query) -> {
                    requests[0]++;
                    return CompletableFuture.completedFuture(replies.get(to.getPort() - BASE_PORT));
                });
            long elapsed = System.nanoTime() - start;
            long allocated = allocation.getThreadAllocatedBytes(thread) - allocatedBefore;
            int nearestPort = result.closest().getFirst().address.getPort();
            if (result.closest().size() != IterativeLookup.K || nearestPort != BASE_PORT + count - 1
                || result.peers().size() != requests[0]) {
                throw new IllegalStateException("Lookup did not converge or lost peers");
            }
            if (trial >= 0) {
                System.out.printf("%d,%d,%d,%d,%d,%d,%d%n", trial + 1, count, elapsed, allocated, requests[0],
                    result.peers().size(), nearestPort);
            }
        }
    }
}
