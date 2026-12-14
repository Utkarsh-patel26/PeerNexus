package com.example.jtorrent.nat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.net.DatagramLink;
import com.example.jtorrent.support.nat.NatBox;
import com.example.jtorrent.support.nat.NatNetwork;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class NatNetworkTest {

    private static InetSocketAddress at(String ip, int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(ip), port);
    }

    private NatNetwork network() {
        return new NatNetwork(System::currentTimeMillis, new Random(3), null);
    }

    private static final java.util.Map<DatagramLink, BlockingQueue<DatagramLink.Received>> INBOXES =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** The next datagram on a link; one reader per link, so a wait that timed out cannot swallow a later datagram. */
    private static DatagramLink.Received take(DatagramLink link, long millis) throws Exception {
        BlockingQueue<DatagramLink.Received> inbox = INBOXES.computeIfAbsent(link, l -> {
            BlockingQueue<DatagramLink.Received> queue = new java.util.concurrent.LinkedBlockingQueue<>();
            Thread reader = new Thread(() -> {
                try {
                    for (DatagramLink.Received r = l.receive(); r != null; r = l.receive()) {
                        queue.add(r);
                    }
                } catch (java.io.IOException e) {
                    // the link was closed
                }
            }, "nat-test-reader");
            reader.setDaemon(true);
            reader.start();
            return queue;
        });
        DatagramLink.Received next = inbox.poll(millis, TimeUnit.MILLISECONDS);
        if (next == null) {
            throw new java.util.concurrent.TimeoutException("nothing arrived within " + millis + " ms");
        }
        return next;
    }

    @Test
    void aReplyThroughAPortRestrictedNatReachesTheHostButAStrangerDoesNot() throws Exception {
        try (NatNetwork net = network()) {
            NatNetwork.Node server = net.node("server", "203.0.113.5");
            NatNetwork.Node stranger = net.node("stranger", "203.0.113.6");
            NatNetwork.Node home = net.node("home", "192.168.1.2",
                    net.nat(NatBox.Type.PORT_RESTRICTED, "198.51.100.7").allocation(NatBox.Allocation.PRESERVING));
            DatagramLink serverLink = server.bindUdp(7000);
            DatagramLink strangerLink = stranger.bindUdp(7001);
            DatagramLink homeLink = home.bindUdp(6881);

            homeLink.send(new byte[] {1}, at("203.0.113.5", 7000));
            DatagramLink.Received arrived = take(serverLink, 5_000);
            assertThat(arrived.from()).as("the server sees the router's address").isEqualTo(at("198.51.100.7", 6881));

            strangerLink.send(new byte[] {9}, at("198.51.100.7", 6881));
            serverLink.send(new byte[] {2}, arrived.from());
            DatagramLink.Received reply = take(homeLink, 5_000);
            assertThat(reply.data()[0]).as("the first datagram to reach the host is the server's").isEqualTo((byte) 2);
            assertThat(net.dropped()).isGreaterThanOrEqualTo(1);
        }
    }

    @Test
    void twoHostsBehindOneRouterReachEachOtherThroughItsPublicAddressOnlyWithHairpinning() throws Exception {
        for (boolean hairpin : new boolean[] {false, true}) {
            try (NatNetwork net = network()) {
                NatBox router = net.nat(NatBox.Type.FULL_CONE, "198.51.100.7").allocation(NatBox.Allocation.PRESERVING)
                        .hairpin(hairpin);
                NatNetwork.Node a = net.node("a", "192.168.1.2", router);
                NatNetwork.Node b = net.node("b", "192.168.1.3", router);
                NatNetwork.Node server = net.node("server", "203.0.113.5");
                DatagramLink aLink = a.bindUdp(6881);
                DatagramLink bLink = b.bindUdp(7000);
                DatagramLink serverLink = server.bindUdp(7001);
                // b opens its mapping by talking to the server; a then sends to that public address
                bLink.send(new byte[] {1}, at("203.0.113.5", 7001));
                InetSocketAddress bPublic = take(serverLink, 5_000).from();

                aLink.send(new byte[] {5}, bPublic);

                if (hairpin) {
                    assertThat(take(bLink, 5_000).data()[0]).isEqualTo((byte) 5);
                } else {
                    await().atMost(Duration.ofSeconds(5)).until(() -> net.dropped() >= 1);
                    assertThatThrownBy(() -> take(bLink, 300)).isInstanceOf(java.util.concurrent.TimeoutException.class);
                }
            }
        }
    }

    @Test
    void lossFollowsTheSeedAndLatencyDelaysDelivery() throws Exception {
        int[] delivered = new int[2];
        for (int run = 0; run < 2; run++) {
            try (NatNetwork net = new NatNetwork(System::currentTimeMillis, new Random(77), null).loss(0.5)) {
                DatagramLink a = net.node("a", "203.0.113.5").bindUdp(1);
                DatagramLink b = net.node("b", "203.0.113.6").bindUdp(2);
                for (int i = 0; i < 200; i++) {
                    a.send(new byte[] {1}, at("203.0.113.6", 2));
                }
                delivered[run] = net.delivered();
                assertThat(net.delivered() + net.dropped()).isEqualTo(200);
                assertThat(b.localPort()).isEqualTo(2);
            }
        }
        assertThat(delivered[0]).as("the same seed loses the same datagrams").isEqualTo(delivered[1]);
        assertThat(delivered[0]).isBetween(60, 140);

        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try (NatNetwork slow = new NatNetwork(System::currentTimeMillis, new Random(1), scheduler).latency(200)) {
            DatagramLink a = slow.node("a", "203.0.113.5").bindUdp(1);
            DatagramLink b = slow.node("b", "203.0.113.6").bindUdp(2);
            long start = System.nanoTime();
            a.send(new byte[] {1}, at("203.0.113.6", 2));
            take(b, 5_000);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(190));
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    void aHostBehindAHomeRouterAndACarrierNatIsReachedThroughBothOnceItHasSent() throws Exception {
        try (NatNetwork net = network()) {
            NatBox home = net.nat(NatBox.Type.PORT_RESTRICTED, "100.64.0.2").allocation(NatBox.Allocation.PRESERVING);
            NatBox carrier = net.nat(NatBox.Type.PORT_RESTRICTED, "198.51.100.7")
                    .allocation(NatBox.Allocation.PRESERVING);
            NatNetwork.Node phone = net.node("phone", "192.168.1.2", home, carrier);
            // another household behind the same carrier address space must not be confused with this one
            NatNetwork.Node other = net.node("other", "192.168.1.2",
                    net.nat(NatBox.Type.PORT_RESTRICTED, "100.64.0.3").allocation(NatBox.Allocation.PRESERVING),
                    carrier);
            NatNetwork.Node server = net.node("server", "203.0.113.5");
            DatagramLink phoneLink = phone.bindUdp(6881);
            DatagramLink otherLink = other.bindUdp(6881);
            DatagramLink serverLink = server.bindUdp(7000);

            phoneLink.send(new byte[] {1}, at("203.0.113.5", 7000));
            InetSocketAddress seen = take(serverLink, 5_000).from();
            assertThat(seen.getAddress().getHostAddress()).isEqualTo("198.51.100.7");

            serverLink.send(new byte[] {2}, seen);
            assertThat(take(phoneLink, 5_000).data()[0]).isEqualTo((byte) 2);
            assertThatThrownBy(() -> take(otherLink, 300)).as("the other household hears nothing")
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);

            // the other household, with the same private address, gets its own answer and the first hears none of it
            otherLink.send(new byte[] {1}, at("203.0.113.5", 7000));
            InetSocketAddress otherSeen = take(serverLink, 5_000).from();
            serverLink.send(new byte[] {3}, otherSeen);
            assertThat(take(otherLink, 5_000).data()[0]).isEqualTo((byte) 3);
            assertThatThrownBy(() -> take(phoneLink, 300)).isInstanceOf(java.util.concurrent.TimeoutException.class);
        }
    }

    @Test
    void aListeningPublicHostAcceptsAndDataFlowsBothWaysUntilTheSocketCloses() throws Exception {
        try (NatNetwork net = network()) {
            NatNetwork.Node server = net.node("server", "203.0.113.5");
            NatNetwork.Node client = net.node("client", "203.0.113.6");
            BlockingQueue<Socket> accepted = server.listenTcp(6881);

            Socket socket = client.dialer().dial(6881, at("203.0.113.5", 6881), 5_000);
            Socket onServer = accepted.poll(5, TimeUnit.SECONDS);

            socket.getOutputStream().write(new byte[] {1, 2, 3});
            assertThat(onServer.getInputStream().readNBytes(3)).containsExactly(1, 2, 3);
            onServer.getOutputStream().write(new byte[] {4});
            assertThat(socket.getInputStream().read()).isEqualTo(4);
            onServer.setSoTimeout(100);
            assertThatThrownBy(() -> onServer.getInputStream().read()).isInstanceOf(SocketTimeoutException.class);
            socket.close();
            assertThat(onServer.getInputStream().read()).as("end of stream once the other side closed").isEqualTo(-1);
        }
    }

    @org.junit.jupiter.api.RepeatedTest(40)
    void twoHostsBehindPortRestrictedRoutersThatConnectToEachOtherAtOnceGetOneConnection() throws Exception {
        try (NatNetwork net = network()) {
            NatNetwork.Node a = net.node("a", "192.168.1.2",
                    net.nat(NatBox.Type.PORT_RESTRICTED, "198.51.100.10").allocation(NatBox.Allocation.PRESERVING));
            NatNetwork.Node b = net.node("b", "192.168.1.2",
                    net.nat(NatBox.Type.PORT_RESTRICTED, "198.51.100.20").allocation(NatBox.Allocation.PRESERVING));
            CompletableFuture<Socket> fromA = java.util.concurrent.CompletableFuture.supplyAsync(() -> dial(a,
                    "198.51.100.20"));
            CompletableFuture<Socket> fromB = java.util.concurrent.CompletableFuture.supplyAsync(() -> dial(b,
                    "198.51.100.10"));

            Socket sa = fromA.get(10, TimeUnit.SECONDS);
            Socket sb = fromB.get(10, TimeUnit.SECONDS);

            sa.getOutputStream().write(new byte[] {42});
            assertThat(sb.getInputStream().read()).isEqualTo(42);
            assertThat(sa.getRemoteSocketAddress()).isEqualTo(at("198.51.100.20", 6881));
            assertThat(sb.getRemoteSocketAddress()).isEqualTo(at("198.51.100.10", 6881));
        }
    }

    @Test
    void manyPairsOfSimultaneousDialsEachGetTheTwoHalvesOfTheSameConnection() throws Exception {
        try (NatNetwork net = network()) {
            for (int round = 0; round < 120; round++) {
                String a = "198.51." + (round % 100) + "." + (10 + round / 100);
                String b = "198.52." + (round % 100) + "." + (10 + round / 100);
                NatNetwork.Node nodeA = net.node("a" + round, "192.168.1.2",
                        net.nat(NatBox.Type.PORT_RESTRICTED, a).allocation(NatBox.Allocation.PRESERVING));
                NatNetwork.Node nodeB = net.node("b" + round, "192.168.1.2",
                        net.nat(NatBox.Type.PORT_RESTRICTED, b).allocation(NatBox.Allocation.PRESERVING));
                java.util.concurrent.CyclicBarrier together = new java.util.concurrent.CyclicBarrier(2);
                CompletableFuture<Socket> fromA = CompletableFuture.supplyAsync(() -> {
                    rendezvous(together);
                    return dial(nodeA, b);
                });
                CompletableFuture<Socket> fromB = CompletableFuture.supplyAsync(() -> {
                    rendezvous(together);
                    return dial(nodeB, a);
                });

                try (Socket sa = fromA.get(20, TimeUnit.SECONDS); Socket sb = fromB.get(20, TimeUnit.SECONDS)) {
                    sa.getOutputStream().write(new byte[] {(byte) round});
                    sb.setSoTimeout(5_000);
                    assertThat(sb.getInputStream().read()).as("round %d: what A sends reaches B", round)
                            .isEqualTo(round);
                    sb.getOutputStream().write(new byte[] {(byte) (round + 1)});
                    sa.setSoTimeout(5_000);
                    assertThat(sa.getInputStream().read()).as("round %d: and back", round).isEqualTo(round + 1);
                }
            }
        }
    }

    private static void rendezvous(java.util.concurrent.CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Socket dial(NatNetwork.Node node, String to) {
        try {
            return node.dialer().dial(6881, at(to, 6881), 8_000);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aConnectionToAHostNobodyListensOnTimesOutAndAHostBehindANatCannotBeDialledCold() throws Exception {
        try (NatNetwork net = network()) {
            NatNetwork.Node server = net.node("server", "203.0.113.5");
            NatNetwork.Node home = net.node("home", "192.168.1.2",
                    net.nat(NatBox.Type.PORT_RESTRICTED, "198.51.100.7").allocation(NatBox.Allocation.PRESERVING));
            home.listenTcp(6881);
            NatNetwork.Node client = net.node("client", "203.0.113.6");

            assertThatThrownBy(() -> client.dialer().dial(6881, at("203.0.113.5", 6881), 400))
                    .isInstanceOf(SocketTimeoutException.class);
            assertThatThrownBy(() -> client.dialer().dial(6881, at("198.51.100.7", 6881), 400))
                    .as("nothing mapped it, so the router drops the SYN").isInstanceOf(SocketTimeoutException.class);
            assertThat(server.toString()).isEqualTo("server");
        }
    }
}
