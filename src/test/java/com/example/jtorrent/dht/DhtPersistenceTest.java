package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class DhtPersistenceTest {

    @TempDir
    Path tempDir;

    private static InetSocketAddress loopback(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }

    @Test
    void nodeIdAndRoutingTableSurviveStopAndStart() throws Exception {
        Path file = tempDir.resolve("state").resolve("dht.state");
        byte[] savedId;
        List<InetSocketAddress> savedNodes;
        try (DhtNode first = new DhtNode(DhtSettings.loopback().random(new Random(1)).stateFile(file))) {
            savedId = first.getNodeId().clone();
            Random random = new Random(2);
            for (int bucket : new int[] {10, 40, 80, 120, 150}) {
                first.addNode(RoutingTable.randomIdInBucket(savedId, bucket, random), loopback(30_000 + bucket));
            }
            first.addNode(RoutingTable.randomIdInBucket(savedId, 100, random),
                    new InetSocketAddress(InetAddress.getByName("2001:db8::7"), 6881));
            savedNodes = first.getWorkingNodes();
            assertThat(savedNodes).hasSize(6);
        }

        assertThat(file).as("written when the node stopped").exists();

        try (DhtNode second = new DhtNode(DhtSettings.loopback().random(new Random(999)).stateFile(file))) {
            assertThat(second.getNodeId()).as("same identity after restart").isEqualTo(savedId);
            assertThat(second.getWorkingNodes()).containsExactlyInAnyOrderElementsOf(savedNodes);
        }
    }

    @Test
    void aCorruptStateFileIsIgnoredAndTheNodeStartsFresh() throws Exception {
        Path file = tempDir.resolve("dht.state");
        Files.writeString(file, "this is not bencode");

        try (DhtNode node = new DhtNode(DhtSettings.loopback().random(new Random(5)).stateFile(file))) {
            assertThat(node.getNodeId()).hasSize(20);
            assertThat(node.getWorkingNodes()).isEmpty();
        }
    }

    @Test
    void aMissingStateFileMeansAFreshNodeAndIsCreatedOnClose() throws Exception {
        Path file = tempDir.resolve("fresh.state");

        try (DhtNode node = new DhtNode(DhtSettings.loopback().random(new Random(6)).stateFile(file))) {
            assertThat(node.getWorkingNodes()).isEmpty();
        }

        assertThat(file).exists();
    }

    @Test
    void withoutAStateFileNothingIsWritten() throws Exception {
        try (DhtNode node = new DhtNode(DhtSettings.loopback().random(new Random(7)))) {
            node.addNode(RoutingTable.randomIdInBucket(node.getNodeId(), 50, new Random(1)), loopback(31_000));
        }

        try (var files = Files.list(tempDir)) {
            assertThat(files).isEmpty();
        }
    }
}
