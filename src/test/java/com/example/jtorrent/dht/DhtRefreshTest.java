package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.BencodeParser;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Buckets untouched for 15 minutes (injected clock) are refreshed with a lookup of a random id inside them. */
@Timeout(30)
class DhtRefreshTest {

    private static final long MINUTE = 60_000;

    /** A raw node that records the target of the first find_node it gets and answers with no nodes. */
    private static CompletableFuture<byte[]> listen(DatagramSocket fake, byte[] fakeId) {
        CompletableFuture<byte[]> target = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try {
                byte[] buffer = new byte[2048];
                while (!fake.isClosed()) {
                    DatagramPacket in = new DatagramPacket(buffer, buffer.length);
                    fake.receive(in);
                    @SuppressWarnings("unchecked")
                    Map<String, Object> query = (Map<String, Object>) new BencodeParser(
                            java.util.Arrays.copyOf(buffer, in.getLength())).parse();
                    if ("find_node".equals(new String((byte[]) query.get("q")))) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> args = (Map<String, Object>) query.get("a");
                        target.complete((byte[]) args.get("target"));
                    }
                    Map<String, Object> r = new HashMap<>();
                    r.put("id", fakeId);
                    r.put("nodes", new byte[0]);
                    Map<String, Object> reply = new HashMap<>();
                    reply.put("t", query.get("t"));
                    reply.put("y", "r");
                    reply.put("r", r);
                    byte[] out = BencodeParser.encode(reply);
                    fake.send(new DatagramPacket(out, out.length, in.getSocketAddress()));
                }
            } catch (Exception e) {
                // socket closed at the end of the test
            }
        }, "fake-dht-node");
        thread.setDaemon(true);
        thread.start();
        return target;
    }

    @Test
    void staleBucketIsRefreshedWithARandomIdInsideThatBucketAndOnlyOnce() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        try (DatagramSocket fake = new DatagramSocket(0, InetAddress.getLoopbackAddress());
                DhtNode node = new DhtNode(DhtSettings.loopback().clock(now::get).random(new Random(8))
                        .requestTimeoutMillis(2_000))) {
            int bucket = 90;
            byte[] fakeId = RoutingTable.randomIdInBucket(node.getNodeId(), bucket, new Random(1));
            CompletableFuture<byte[]> target = listen(fake, fakeId);
            node.addNode(fakeId, new InetSocketAddress(InetAddress.getLoopbackAddress(), fake.getLocalPort()));

            now.addAndGet(14 * MINUTE);
            assertThat(node.refreshStaleBuckets()).as("not stale yet").isZero();

            now.addAndGet(2 * MINUTE);
            assertThat(node.refreshStaleBuckets()).as("stale after 16 minutes").isEqualTo(1);

            byte[] asked = target.get(5, TimeUnit.SECONDS);
            assertThat(RoutingTable.bucketIndex(node.getNodeId(), asked)).isEqualTo(bucket);
            assertThat(node.refreshStaleBuckets()).as("refreshing made it fresh again").isZero();
        }
    }

    @Test
    void refreshFiresWhenTheInjectedTimerIsDrivenByHandAndNoRealTimerRuns() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        com.example.jtorrent.support.ManualPeriodic timer = new com.example.jtorrent.support.ManualPeriodic();
        try (DatagramSocket fake = new DatagramSocket(0, InetAddress.getLoopbackAddress());
                DhtNode node = new DhtNode(DhtSettings.loopback().clock(now::get).random(new Random(8))
                        .requestTimeoutMillis(2_000).timer(timer))) {
            assertThat(timer.periods()).as("refresh is scheduled on the injected runner, every minute")
                    .containsExactly(60_000L);
            int bucket = 77;
            byte[] fakeId = RoutingTable.randomIdInBucket(node.getNodeId(), bucket, new Random(1));
            CompletableFuture<byte[]> target = listen(fake, fakeId);
            node.addNode(fakeId, new InetSocketAddress(InetAddress.getLoopbackAddress(), fake.getLocalPort()));

            timer.fire();
            assertThat(target.isDone()).as("nothing stale after 0 minutes").isFalse();

            now.addAndGet(16 * MINUTE);
            timer.fire();

            byte[] asked = target.get(5, TimeUnit.SECONDS);
            assertThat(RoutingTable.bucketIndex(node.getNodeId(), asked)).isEqualTo(bucket);
        }
    }
}
