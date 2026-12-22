package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.DhtSettings;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.relay.RelayClient;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayEndpoint;
import com.example.jtorrent.relay.RelayServer;
import com.example.jtorrent.relay.RelaySession;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SenderLocatorTest {

    @TempDir
    Path tempDir;

    private final List<DhtNode> nodes = new ArrayList<>();
    private final List<RelayServer> relays = new ArrayList<>();
    private final List<AutoCloseable> open = new ArrayList<>();
    private final LinkedBlockingQueue<RelaySession> senderSessions = new LinkedBlockingQueue<>();
    private NodeIdentity sender;
    private NodeIdentity recipient;

    @BeforeEach
    void setUp() throws Exception {
        sender = new IdentityStore(tempDir.resolve("sender")).loadOrCreate();
        recipient = new IdentityStore(tempDir.resolve("recipient")).loadOrCreate();
        for (int i = 0; i < 6; i++) {
            DhtNode node = new DhtNode(DhtSettings.loopback().random(new Random(9_300 + i))
                    .requestTimeoutMillis(1_500).bootstrapBackoffMillis(10));
            nodes.add(node);
            if (i > 0) {
                node.bootstrap(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(),
                        nodes.get(i - 1).getPort())));
            }
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : open) {
            closeable.close();
        }
        nodes.forEach(DhtNode::close);
        relays.forEach(RelayServer::close);
    }

    private RelayEndpoint relay() throws Exception {
        RelayServer server = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0)
                .ipRates(0, 0));
        server.start();
        relays.add(server);
        return RelayEndpoint.parse("tcp://127.0.0.1:" + server.tcpPort());
    }

    private RelayEndpoint deadRelay() throws IOException {
        try (ServerSocket probe = new ServerSocket(0)) {
            return RelayEndpoint.parse("tcp://127.0.0.1:" + probe.getLocalPort());
        }
    }

    /** The sender registers at a relay and accepts whoever asks. */
    private void senderAt(RelayEndpoint endpoint) throws Exception {
        RelayClient client = RelayClient.connect(endpoint, sender, new RelayClient.Incoming() {
            @Override
            public boolean accept(byte[] fromNodeId, byte[] tag) {
                return true;
            }

            @Override
            public void opened(RelaySession session, byte[] fromNodeId, byte[] tag) {
                senderSessions.add(session);
            }
        }, null);
        open.add(client);
    }

    private void publish(String... relayAddresses) {
        new RecordPublisher(nodes.get(0), sender, () -> new SenderRecord(List.of(relayAddresses), List.of()),
                (period, task) -> () -> { }, () -> 5_000_000L).publishNow();
    }

    private SenderLocator locator(DhtNode dht) {
        return new SenderLocator(dht, Duration.ofSeconds(5));
    }

    @Test
    void aLinkWithAStaleRelayFindsTheSendersNewRelayThroughTheDhtAndConnects() throws Exception {
        RelayEndpoint stale = deadRelay();
        RelayEndpoint current = relay();
        senderAt(current);
        publish(current.url());

        SenderLocator.Found found = locator(nodes.get(5)).open(sender.nodeId(), List.of(stale), new byte[32]);
        open.add(found.client());

        assertThat(found.fromDht()).isTrue();
        assertThat(found.via()).isEqualTo(current);
        RelaySession atSender = senderSessions.poll(10, TimeUnit.SECONDS);
        assertThat(atSender).isNotNull();
        found.session().send("hello sender".getBytes(StandardCharsets.UTF_8));
        assertThat(new String(atSender.receive(Duration.ofSeconds(10)), StandardCharsets.UTF_8))
                .isEqualTo("hello sender");
    }

    /** A relay ends the older of two connections of one node: a download must not cost the one that carries the rooms. */
    @Test
    void downloadsThroughARelayLeaveEachOtherAndTheRegisteredConnectionAlone() throws Exception {
        RelayEndpoint endpoint = relay();
        senderAt(endpoint);
        RelayClient registered = RelayClient.connect(endpoint, recipient, new RelayClient.Incoming() {
            @Override
            public boolean accept(byte[] fromNodeId, byte[] tag) {
                return false;
            }

            @Override
            public void opened(RelaySession session, byte[] fromNodeId, byte[] tag) {
                session.close();
            }
        }, null);
        open.add(registered);

        SenderLocator.Found first = locator(null).open(sender.nodeId(), List.of(endpoint), new byte[32]);
        open.add(first.client());
        SenderLocator.Found second = locator(null).open(sender.nodeId(), List.of(endpoint), new byte[32]);
        open.add(second.client());

        assertThat(registered.open(sender.nodeId(), new byte[32], Duration.ofSeconds(10)).isClosed()).isFalse();
        for (SenderLocator.Found found : List.of(first, second)) {
            RelaySession atSender = senderSessions.poll(10, TimeUnit.SECONDS);
            assertThat(atSender).isNotNull();
            atSender.send(new byte[] {7});
            assertThat(found.session().receive(Duration.ofSeconds(10))).containsExactly(7);
        }
    }

    @Test
    void failedDirectUpgradeLeavesTheOngoingRelayedTransferUsable() throws Exception {
        RelayEndpoint endpoint = relay();
        senderAt(endpoint);
        var punch = org.mockito.Mockito.mock(com.example.jtorrent.holepunch.PunchService.class);
        SenderPaths paths = SenderPaths.through(sender.nodeId(), List.of(endpoint), locator(null), () -> punch);
        var transfer = paths.opener().open(paths.relayAddress(), 5_000);
        try {
            RelaySession remote = senderSessions.poll(5, TimeUnit.SECONDS);
            assertThat(remote).isNotNull();
            transfer.session().send(new byte[] {1});
            assertThat(remote.receive(Duration.ofSeconds(5))).containsExactly(1);
            assertThat(paths.punchDirect()).isEmpty();
            assertThat(senderSessions.poll(5, TimeUnit.SECONDS)).as("coordination opened separately").isNotNull();
            transfer.session().send(new byte[] {2});
            assertThat(remote.receive(Duration.ofSeconds(5))).containsExactly(2);
            assertThat(relays.get(0).registeredNodes()).isEqualTo(2);
        } finally {
            transfer.session().close();
            transfer.onClose().run();
            paths.close();
        }
    }

    @Test
    void aRelayInTheLinkThatWorksIsUsedWithoutAskingTheDht() throws Exception {
        RelayEndpoint current = relay();
        senderAt(current);

        SenderLocator.Found found = locator(null).open(sender.nodeId(), List.of(current), new byte[32]);
        open.add(found.client());

        assertThat(found.fromDht()).isFalse();
        assertThat(found.via()).isEqualTo(current);
        assertThat(senderSessions.poll(10, TimeUnit.SECONDS)).isNotNull();
    }

    @Test
    void aLinkRelayWhereTheSenderIsNotRegisteredIsSkippedForOneThatIs() throws Exception {
        RelayEndpoint wrongPlace = relay();
        RelayEndpoint rightPlace = relay();
        senderAt(rightPlace);
        publish(rightPlace.url());

        SenderLocator.Found found = locator(nodes.get(4)).open(sender.nodeId(), List.of(wrongPlace), new byte[32]);
        open.add(found.client());

        assertThat(found.via()).isEqualTo(rightPlace);
        assertThat(found.fromDht()).isTrue();
    }

    @Test
    void whenNeitherTheLinkNorTheDhtHasAWorkingRelayTheMessageSaysTheSenderWasNotFound() throws Exception {
        publish(deadRelay().url());

        assertThatThrownBy(() -> locator(nodes.get(5)).open(sender.nodeId(), List.of(deadRelay()), new byte[32]))
                .isInstanceOf(IOException.class).hasMessageContaining("could not be reached");
    }

    @Test
    void aSenderWithNoRecordAndNoLinkRelayIsReportedWithoutHanging() throws Exception {
        assertThatThrownBy(() -> locator(nodes.get(5)).open(sender.nodeId(), List.of(), new byte[32]))
                .isInstanceOf(IOException.class);
        assertThat(locator(nodes.get(5)).lookup(sender.nodeId())).isEmpty();
    }

    @Test
    void theLookupReturnsTheRecordThatWasPublished() throws Exception {
        publish("https://relay.example.org");

        assertThat(locator(nodes.get(3)).lookup(sender.nodeId())).hasValueSatisfying(record ->
                assertThat(record.relays()).containsExactly("https://relay.example.org"));
    }
}
