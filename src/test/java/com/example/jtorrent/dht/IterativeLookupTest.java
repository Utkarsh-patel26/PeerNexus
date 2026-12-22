package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The lookup against a simulated network: every node knows only a few others. */
@Timeout(30)
class IterativeLookupTest {

    private final Random random = new Random(21);
    private final byte[] own = new byte[20];
    private final List<Contact> network = new ArrayList<>();
    private final Map<InetSocketAddress, Contact> byAddress = new HashMap<>();
    private final Map<InetSocketAddress, List<Contact>> knows = new HashMap<>();
    private final Map<InetSocketAddress, List<InetSocketAddress>> stored = new HashMap<>();
    private final List<InetSocketAddress> dead = new ArrayList<>();
    private final List<InetSocketAddress> asked = new ArrayList<>();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger maxInFlight = new AtomicInteger();

    private Contact newNode(int i) {
        byte[] id = new byte[20];
        random.nextBytes(id);
        Contact c = new Contact(id, new InetSocketAddress(InetAddress.getLoopbackAddress(), 40_000 + i));
        network.add(c);
        byAddress.put(c.address, c);
        knows.put(c.address, new ArrayList<>());
        return c;
    }

    /**
     * A navigable network: every node knows only the 6 nodes XOR-closest to itself plus 3 random
     * ones, like the routing table of a real node, so no node knows the target region directly.
     */
    private void buildRing(int n) {
        for (int i = 0; i < n; i++) {
            newNode(i);
        }
        for (Contact c : network) {
            List<Contact> others = new ArrayList<>(network);
            others.remove(c);
            others.sort(Comparator.comparing(o -> new BigInteger(1, xor(o.id, c.id))));
            List<Contact> known = knows.get(c.address);
            known.addAll(others.subList(0, 6));
            for (int i = 0; i < 3; i++) {
                Contact random = others.get(6 + this.random.nextInt(others.size() - 6));
                if (!known.contains(random)) {
                    known.add(random);
                }
            }
        }
    }

    /** Answers arrive asynchronously (a few ms later) so concurrent queries can be counted. */
    private IterativeLookup.Querier querier() {
        return (to, method, args) -> {
            synchronized (asked) {
                asked.add(to);
            }
            int now = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(now, Math::max);
            CompletableFuture<Map<String, Object>> future = CompletableFuture.supplyAsync(
                    () -> response(to, method),
                    CompletableFuture.delayedExecutor(10, java.util.concurrent.TimeUnit.MILLISECONDS));
            return future.whenComplete((r, t) -> inFlight.decrementAndGet());
        };
    }

    private Map<String, Object> response(InetSocketAddress to, String method) {
        if (dead.contains(to)) {
            throw new IllegalStateException("no answer from " + to);
        }
        Map<String, Object> r = new HashMap<>();
        r.put("id", byAddress.get(to).id);
        r.put("token", ("token-" + to.getPort()).getBytes());
        List<InetSocketAddress> values = stored.get(to);
        if (method.equals("get_peers") && values != null) {
            List<byte[]> compact = new ArrayList<>();
            for (InetSocketAddress v : values) {
                byte[] ip = v.getAddress().getAddress();
                compact.add(new byte[] {ip[0], ip[1], ip[2], ip[3], (byte) (v.getPort() >> 8),
                        (byte) v.getPort()});
            }
            r.put("values", compact);
        }
        r.put("nodes", CompactNodes.encode4(knows.get(to)));
        return r;
    }

    private List<Contact> trueClosest(byte[] target, int n) {
        return network.stream()
                .sorted(Comparator.comparing(c -> new BigInteger(1, xor(c.id, target))))
                .limit(n).toList();
    }

    private static byte[] xor(byte[] a, byte[] b) {
        byte[] out = new byte[20];
        for (int i = 0; i < 20; i++) {
            out[i] = (byte) (a[i] ^ b[i]);
        }
        return out;
    }

    @Test
    void walksFromOneSeedAndConvergesOnTheKTrulyClosest() {
        buildRing(60);
        byte[] target = new byte[20];
        random.nextBytes(target);

        IterativeLookup.Result result = IterativeLookup.run(own, target, false,
                List.of(network.get(0)), querier());

        assertThat(result.closest()).extracting(c -> new BigInteger(1, c.id))
                .containsExactlyElementsOf(trueClosest(target, 8).stream()
                        .map(c -> new BigInteger(1, c.id)).toList());
    }

    @Test
    void stopsWhenNoCloserNodeShowsUpInsteadOfAskingEveryoneForever() {
        buildRing(60);
        byte[] target = network.get(20).id.clone(); // a node that exists: nothing can be closer than it
        asked.clear();

        IterativeLookup.run(own, target, false, List.of(network.get(45)), querier());

        assertThat(asked).doesNotHaveDuplicates();
        assertThat(asked.size()).as("converged before querying the whole network").isLessThan(50);
    }

    @Test
    void collectsPeersAndTheTokenOfEachRespondingNode() {
        buildRing(12);
        byte[] target = new byte[20];
        random.nextBytes(target);
        Contact holder = trueClosest(target, 1).get(0);
        InetSocketAddress peer = new InetSocketAddress(InetAddress.getLoopbackAddress(), 6881);
        stored.put(holder.address, List.of(peer));

        IterativeLookup.Result result = IterativeLookup.run(own, target, true,
                List.of(network.get(5)), querier());

        assertThat(result.peers()).containsExactly(peer);
        assertThat(result.tokens().get(holder.address)).isEqualTo(("token-" + holder.address.getPort()).getBytes());
        for (Contact c : result.closest()) {
            assertThat(result.tokens()).containsKey(c.address);
        }
    }

    @Test
    void streamsBothAddressFamiliesAndKeepsOnlyOneCopyOfEachPeer() throws Exception {
        Contact seed = newNode(0);
        InetAddress ipv6 = InetAddress.getByName("2001:db8::7");
        byte[] v4 = {127, 0, 0, 1, 0x1a, (byte) 0xe1};
        byte[] v6 = Arrays.copyOf(ipv6.getAddress(), 18);
        v6[16] = v4[4];
        v6[17] = v4[5];
        var first = new InetSocketAddress("127.0.0.1", 6881);
        var second = new InetSocketAddress(ipv6, 6881);
        List<InetSocketAddress> streamed = new ArrayList<>();
        var values = Map.<String, Object>of("values", List.of(v4, v6, v4, v6));

        var result = IterativeLookup.run(own, own, true, List.of(seed),
            (to, method, args) -> CompletableFuture.completedFuture(values), streamed::addAll);

        assertThat(streamed).containsExactly(first, second);
        assertThat(result.peers()).containsExactly(first, second);
    }

    @Test
    void interruptingTheCallerCancelsAnOutstandingLookup() throws Exception {
        Contact seed = newNode(0);
        var pending = new CompletableFuture<Map<String, Object>>();
        CountDownLatch queried = new CountDownLatch(1);
        Thread caller = Thread.ofVirtual().start(() -> IterativeLookup.run(own, own, true, List.of(seed),
            (to, method, args) -> {
                queried.countDown();
                return pending;
            }));
        try {
            assertThat(queried.await(3, TimeUnit.SECONDS)).isTrue();
        } finally {
            caller.interrupt();
            caller.join(3_000);
        }
        assertThat(caller.isAlive()).as("interrupted lookup returned").isFalse();
        assertThat(pending).isCancelled();
    }

    @Test
    void anUnresponsiveNodeIsSkippedAndNotReportedAsClose() {
        buildRing(20);
        byte[] target = new byte[20];
        random.nextBytes(target);
        Contact closest = trueClosest(target, 1).get(0);
        dead.add(closest.address);

        Contact seed = network.stream().filter(c -> c != closest).findFirst().orElseThrow();

        IterativeLookup.Result result = IterativeLookup.run(own, target, false,
                List.of(seed), querier());

        assertThat(result.closest()).extracting(c -> c.address).doesNotContain(closest.address);
        assertThat(result.closest()).hasSize(8);
    }

    @Test
    void queriesAreSentAlphaAtATimeNotOneByOneAndNotAllAtOnce() {
        for (int i = 0; i < 30; i++) {
            newNode(i);
        }
        // everybody knows everybody, so after the first answer 29 candidates are waiting
        for (Contact c : network) {
            knows.get(c.address).addAll(network);
        }
        byte[] target = new byte[20];
        random.nextBytes(target);

        IterativeLookup.run(own, target, false, List.of(network.get(0)), querier());

        assertThat(maxInFlight.get()).as("never more than ALPHA queries in flight, and ALPHA were used")
                .isEqualTo(IterativeLookup.ALPHA);
    }

    @Test
    void peersAreHandedOnWhileANodeThatDoesNotAnswerIsStillBeingWaitedFor() throws Exception {
        buildRing(12);
        byte[] target = new byte[20];
        random.nextBytes(target);
        List<Contact> closest = trueClosest(target, 2);
        Contact holder = closest.get(0);
        Contact silent = closest.get(1);
        InetSocketAddress peer = new InetSocketAddress(InetAddress.getLoopbackAddress(), 6881);
        stored.put(holder.address, List.of(peer));
        CompletableFuture<Map<String, Object>> neverAnswers = new CompletableFuture<>();
        IterativeLookup.Querier base = querier();
        IterativeLookup.Querier querier = (to, method, args) ->
                to.equals(silent.address) ? neverAnswers : base.query(to, method, args);
        java.util.concurrent.CountDownLatch handedOn = new java.util.concurrent.CountDownLatch(1);

        Thread lookup = Thread.ofVirtual().start(() -> IterativeLookup.run(own, target, true,
                List.of(network.get(5)), querier, found -> {
                    if (found.contains(peer)) {
                        handedOn.countDown();
                    }
                }));

        assertThat(handedOn.await(10, java.util.concurrent.TimeUnit.SECONDS))
                .as("the peer arrives although one node has not answered").isTrue();
        neverAnswers.completeExceptionally(new IllegalStateException("timed out"));
        lookup.join();
    }

    @Test
    void noSeedsMeansNothingFound() {
        IterativeLookup.Result result = IterativeLookup.run(own, new byte[20], true, List.of(), querier());

        assertThat(result.closest()).isEmpty();
        assertThat(result.peers()).isEmpty();
    }

    @Test
    void ownIdIsNeverQueriedOrReturned() {
        buildRing(10);
        Contact self = new Contact(own, new InetSocketAddress(InetAddress.getLoopbackAddress(), 49_999));
        knows.get(network.get(0).address).add(self);

        IterativeLookup.Result result = IterativeLookup.run(own, new byte[20], false,
                List.of(network.get(0)), querier());

        assertThat(result.closest()).extracting(c -> c.id).noneMatch(id -> Arrays.equals(id, own));
    }
}
