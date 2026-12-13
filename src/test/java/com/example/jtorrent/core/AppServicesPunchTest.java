package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.holepunch.PunchService;
import com.example.jtorrent.holepunch.RelayTags;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.relay.RelayClient;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayEndpoint;
import com.example.jtorrent.relay.RelayServer;
import com.example.jtorrent.relay.RelaySession;
import com.example.jtorrent.utp.UdpPort;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A node that shares accepts a punch session through its relay, opens a direct connection and serves it. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class AppServicesPunchTest {

    @TempDir
    Path tempDir;

    private AppServices services;
    private RelayServer relay;

    @AfterEach
    void tearDown() {
        if (services != null) {
            services.shutdown();
        }
        if (relay != null) {
            relay.close();
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    @Test
    void aNodeAsksForAPunchSessionAndGetsADirectConnectionThatTheSharerServes() throws Exception {
        int relayPort = freePort();
        relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(relayPort, relayPort, 0)
                .ipRates(0, 0));
        relay.start();
        Config config = new Config();
        config.setStateDirectory(tempDir.resolve("state").toString());
        config.setDownloadDirectory(tempDir.resolve("downloads").toString());
        config.setRelays(List.of("tcp://127.0.0.1:" + relay.tcpPort()));
        config.setPort(freePort());
        config.setDhtEnabled(false);
        config.setTransport("utp"); // punch UDP only, so the connection can only arrive through the punch
        services = AppServices.create(new ConfigStore(tempDir.resolve("config.json")), config);
        services.usePunchAddresses(() -> List.of(InetAddress.getLoopbackAddress()));
        NodeIdentity sharer = new IdentityStore(tempDir.resolve("state")).loadOrCreate();
        services.shares();
        await().atMost(Duration.ofSeconds(20)).until(() -> relay.registeredNodes() == 1);

        NodeIdentity me = new IdentityStore(tempDir.resolve("mine")).loadOrCreate();
        try (UdpPort udp = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                RelayClient client = RelayClient.connect(RelayEndpoint.parse("tcp://127.0.0.1:" + relay.tcpPort()), me,
                        new RelayClient.Incoming() {
                            @Override
                            public boolean accept(byte[] fromNodeId, byte[] tag) {
                                return false;
                            }

                            @Override
                            public void opened(RelaySession session, byte[] fromNodeId, byte[] tag) {
                                session.close();
                            }
                        }, null)) {
            PunchService punch = new PunchService(() -> udp, () -> 0,
                    () -> List.of(new com.example.jtorrent.holepunch.Candidate(
                            new InetSocketAddress(InetAddress.getLoopbackAddress(), udp.localPort()),
                            com.example.jtorrent.holepunch.Candidate.Kind.HOST)),
                    System::nanoTime, new Random(3), Duration.ofSeconds(8));
            udp.utp().onAccept(punch::offerInbound);
            RelaySession session = client.open(sharer.nodeId(), RelayTags.punch(new Random(4)), Duration.ofSeconds(10));

            Optional<Socket> direct = punch.initiate(PunchService.channel(session), Duration.ofSeconds(10));

            assertThat(direct).as("a direct connection to the sharer").isPresent();
            try (Socket socket = direct.get()) {
                // the sharer serves it as an incoming peer: bytes that are no BitTorrent handshake end it
                socket.setSoTimeout(20_000);
                socket.getOutputStream().write(new byte[68]);
                socket.getOutputStream().flush();
                assertThat(socket).isInstanceOf(com.example.jtorrent.utp.UtpSocket.class);
                assertThat(socket.getInputStream().read()).as("the sharer closes a connection that is no peer").isEqualTo(-1);
            }
            punch.close();
        }
    }

    @Test
    void aSessionThatIsNotAPunchRequestIsDeclinedAsBefore() throws Exception {
        int relayPort = freePort();
        relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(relayPort, relayPort, 0)
                .ipRates(0, 0));
        relay.start();
        Config config = new Config();
        config.setStateDirectory(tempDir.resolve("state").toString());
        config.setDownloadDirectory(tempDir.resolve("downloads").toString());
        config.setRelays(List.of("tcp://127.0.0.1:" + relay.tcpPort()));
        config.setPort(freePort());
        config.setDhtEnabled(false);
        services = AppServices.create(new ConfigStore(tempDir.resolve("config.json")), config);
        NodeIdentity sharer = new IdentityStore(tempDir.resolve("state")).loadOrCreate();
        services.shares();
        await().atMost(Duration.ofSeconds(20)).until(() -> relay.registeredNodes() == 1);
        NodeIdentity me = new IdentityStore(tempDir.resolve("mine")).loadOrCreate();
        try (RelayClient client = RelayClient.connect(RelayEndpoint.parse("tcp://127.0.0.1:" + relay.tcpPort()), me,
                new RelayClient.Incoming() {
                    @Override
                    public boolean accept(byte[] fromNodeId, byte[] tag) {
                        return false;
                    }

                    @Override
                    public void opened(RelaySession session, byte[] fromNodeId, byte[] tag) {
                        session.close();
                    }
                }, null)) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> client.open(sharer.nodeId(), new byte[32], Duration.ofSeconds(10)))
                    .isInstanceOf(java.io.IOException.class);
        }
    }
}
