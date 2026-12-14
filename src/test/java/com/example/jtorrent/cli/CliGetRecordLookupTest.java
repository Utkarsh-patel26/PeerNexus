package com.example.jtorrent.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.DhtSettings;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.net.RelaySocket;
import com.example.jtorrent.relay.RelayClient;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayEndpoint;
import com.example.jtorrent.relay.RelayServer;
import com.example.jtorrent.relay.RelaySession;
import com.example.jtorrent.share.RecordPublisher;
import com.example.jtorrent.share.SenderPaths;
import com.example.jtorrent.share.SenderRecord;
import com.example.jtorrent.share.ShareLink;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code peernexus get} finds the sender through its DHT record when the relay in the link is gone. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CliGetRecordLookupTest {

    @TempDir
    Path tempDir;

    private final List<DhtNode> nodes = new ArrayList<>();
    private final List<AutoCloseable> open = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : open) {
            closeable.close();
        }
        nodes.forEach(DhtNode::close);
    }

    @Test
    void aLinkWhoseRelayIsDeadReachesTheSenderAtTheRelayItsDhtRecordNames() throws Exception {
        NodeIdentity sender = new IdentityStore(tempDir.resolve("sender")).loadOrCreate();
        for (int i = 0; i < 4; i++) {
            DhtNode node = new DhtNode(DhtSettings.loopback().random(new Random(9_700 + i))
                    .requestTimeoutMillis(1_500).bootstrapBackoffMillis(10));
            nodes.add(node);
            if (i > 0) {
                node.bootstrap(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(),
                        nodes.get(i - 1).getPort())));
            }
        }
        RelayServer server = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0)
                .ipRates(0, 0));
        server.start();
        open.add(server::close);
        RelayEndpoint current = RelayEndpoint.parse("tcp://127.0.0.1:" + server.tcpPort());
        LinkedBlockingQueue<RelaySession> atSender = new LinkedBlockingQueue<>();
        open.add(RelayClient.connect(current, sender, new RelayClient.Incoming() {
            @Override
            public boolean accept(byte[] fromNodeId, byte[] tag) {
                return true;
            }

            @Override
            public void opened(RelaySession session, byte[] fromNodeId, byte[] tag) {
                atSender.add(session);
            }
        }, null));
        new RecordPublisher(nodes.get(0), sender, () -> new SenderRecord(List.of(current.url()), List.of()),
                (period, task) -> () -> { }, () -> 5_000_000L).publishNow();
        URI dead;
        try (ServerSocket probe = new ServerSocket(0)) {
            dead = URI.create("http://127.0.0.1:" + probe.getLocalPort());
        }
        ShareLink link = ShareLink.of(new byte[20], sender.nodeId(), List.of(dead), List.of(), "a.bin", 10L, null);
        Config config = new Config();
        config.setStateDirectory(tempDir.resolve("state").toString());
        config.setDhtEnabled(true);

        SenderPaths paths = Cli.pathsTo(link, config, null, nodes.get(3));

        assertThat(paths).as("a DHT to ask makes paths even when the link's relay is gone").isNotNull();
        RelaySocket.Opened opened = paths.opener().open(paths.relayAddress(), 10_000);
        open.add(opened.session()::close);
        assertThat(atSender.poll(10, TimeUnit.SECONDS)).as("the sender was reached at the relay of its record")
                .isNotNull();
    }

    @Test
    void aLinkWithoutAnyRelayStillGetsPathsWhenADhtCanBeAsked() throws Exception {
        DhtNode node = new DhtNode(DhtSettings.loopback().random(new Random(9_800)).requestTimeoutMillis(500));
        nodes.add(node);
        ShareLink link = ShareLink.of(new byte[20], new byte[32], List.of(), List.of(), "a.bin", 10L, null);
        Config config = new Config();
        config.setStateDirectory(tempDir.resolve("state3").toString());

        assertThat(Cli.pathsTo(link, config, null, node)).isNotNull();
    }

    @Test
    void onlyGetOpensADhtNodeAndOnlyWhenTheDhtIsOn() throws Exception {
        Config on = new Config();
        on.setDhtEnabled(true);
        on.setDhtBootstrapNodes(List.of());
        Config off = new Config();
        off.setDhtEnabled(false);

        assertThat(Cli.recordDhtFor(false, on)).as("a plain download asks no DHT for a record").isNull();
        assertThat(Cli.recordDhtFor(true, off)).isNull();
        DhtNode node = Cli.recordDhtFor(true, on);
        assertThat(node).isNotNull();
        node.close();
    }

    @Test
    void withoutADhtAndWithoutARelayInTheLinkThereAreNoPaths() throws Exception {
        ShareLink link = ShareLink.of(new byte[20], new byte[32], List.of(), List.of("203.0.113.5:6881"), "a.bin", 10L,
                null);
        Config config = new Config();
        config.setStateDirectory(tempDir.resolve("state2").toString());

        assertThat(Cli.pathsTo(link, config, null, null)).isNull();
    }
}
