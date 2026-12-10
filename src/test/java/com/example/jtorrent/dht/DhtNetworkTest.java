package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * About thirty real {@link DhtNode}s on loopback, joined in a chain: each node only ever contacts the
 * node before it, so the node that announces and the node that looks the hash up never talk to each other
 * directly. The lookup has to find the peer by walking the network.
 */
@Timeout(120)
class DhtNetworkTest {

    private static final int NODES = 30;

    private final List<DhtNode> nodes = new ArrayList<>();

    @AfterEach
    void tearDown() {
        nodes.forEach(DhtNode::close);
    }

    private static InetSocketAddress addressOf(DhtNode node) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), node.getPort());
    }

    private void buildChain() throws Exception {
        for (int i = 0; i < NODES; i++) {
            DhtNode node = new DhtNode(DhtSettings.loopback()
                    .random(new Random(1_000 + i))
                    .requestTimeoutMillis(1_500)
                    .bootstrapBackoffMillis(10));
            nodes.add(node);
            if (i > 0) {
                assertThat(node.bootstrap(List.of(addressOf(nodes.get(i - 1))))).as("node %d joins", i).isTrue();
            }
        }
    }

    @Test
    void aNodeAtTheFarEndFindsAPeerAnnouncedByTheOtherEndThroughTheIterativeLookup() throws Exception {
        buildChain();
        DhtNode announcer = nodes.get(0);
        DhtNode finder = nodes.get(NODES - 1);
        byte[] infoHash = hashNeitherEndIsCloseTo(announcer, finder);
        InetSocketAddress peer = new InetSocketAddress(InetAddress.getLoopbackAddress(), 51_413);

        assertThat(finder.getPeers(infoHash)).as("nobody has announced yet").isEmpty();

        announcer.announcePeer(infoHash, 51_413);
        assertThat(finder.storedPeerCount(infoHash)).as("the finder does not hold the peer itself").isZero();
        assertThat(announcer.storedPeerCount(infoHash)).as("nor does the announcer").isZero();
        List<InetSocketAddress> found = finder.getPeers(infoHash);

        assertThat(found).contains(peer);
    }

    /** A hash whose 8 closest nodes include neither end, so the finder can only get the peer over the network. */
    private byte[] hashNeitherEndIsCloseTo(DhtNode announcer, DhtNode finder) {
        Random random = new Random(77);
        while (true) {
            byte[] hash = new byte[20];
            random.nextBytes(hash);
            List<DhtNode> closest = nodes.stream()
                    .sorted((a, b) -> RoutingTable.compareDistance(a.getNodeId(), b.getNodeId(), hash))
                    .limit(RoutingTable.K).toList();
            if (!closest.contains(announcer) && !closest.contains(finder)) {
                return hash;
            }
        }
    }

    @Test
    void everyNodeEndsUpKnowingSeveralOthersNotJustItsIntroducer() throws Exception {
        buildChain();

        for (DhtNode node : nodes.subList(1, NODES)) {
            assertThat(node.getWorkingNodes().size()).as("routing table of a node").isGreaterThanOrEqualTo(3);
        }
    }

    @Test
    void theAnnouncedPeerIsStoredOnTheNodesClosestToTheHashNotOnTheAnnouncer() throws Exception {
        buildChain();
        byte[] infoHash = new byte[20];
        new Random(5).nextBytes(infoHash);

        nodes.get(0).announcePeer(infoHash, 6881);

        long holders = nodes.stream().filter(n -> n.storedPeerCount(infoHash) > 0).count();
        assertThat(holders).as("stored on several of the closest nodes").isBetween(2L, 8L);
        DhtNode closest = nodes.stream().min((a, b) ->
                RoutingTable.compareDistance(a.getNodeId(), b.getNodeId(), infoHash)).orElseThrow();
        assertThat(closest.storedPeerCount(infoHash)).as("the closest node of all holds it").isEqualTo(1);
    }
}
