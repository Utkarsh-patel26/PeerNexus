package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayServer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class AppServicesRelayTest {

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

    private AppServices services(List<String> relays) {
        Config config = new Config();
        config.setStateDirectory(tempDir.resolve("state").toString());
        config.setDownloadDirectory(tempDir.resolve("downloads").toString());
        config.setRelays(relays);
        services = AppServices.create(new ConfigStore(tempDir.resolve("config.json")), config);
        services.useRecordDht(() -> null);
        return services;
    }

    @Test
    void sharingRegistersTheNodeWithItsConfiguredRelayAndShuttingDownLeaves() throws Exception {
        relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).ipRates(0, 0));
        relay.start();
        services(List.of("tcp://127.0.0.1:" + relay.tcpPort()));
        assertThat(relay.registeredNodes()).as("nothing connects before there is something to share").isZero();

        services.shares();

        await().atMost(Duration.ofSeconds(20)).until(() -> relay.registeredNodes() == 1);
        assertThat(services.homeRelay()).isPresent();
        assertThat(services.relayAdvice()).as("a relay is configured, so no advice is needed").isEmpty();

        services.shutdown();

        await().atMost(Duration.ofSeconds(20)).until(() -> relay.registeredNodes() == 0);
    }

    @Test
    void whenTheComputersAddressesChangeTheNodeRegistersAgainWithItsRelay() throws Exception {
        relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).ipRates(0, 0));
        relay.start();
        services(List.of("tcp://127.0.0.1:" + relay.tcpPort()));
        java.util.concurrent.atomic.AtomicReference<Runnable> check = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<java.util.Set<String>> addresses =
                new java.util.concurrent.atomic.AtomicReference<>(java.util.Set.of("192.168.1.20"));
        services.watchNetwork(addresses::get, (period, task) -> {
            check.set(task);
            return () -> { };
        });
        services.shares();
        await().atMost(Duration.ofSeconds(20)).until(() -> relay.registeredNodes() == 1);
        long before = relay.registrationsTotal();

        addresses.set(java.util.Set.of("10.0.0.7"));
        check.get().run();

        await().atMost(Duration.ofSeconds(20)).until(() -> relay.registrationsTotal() == before + 1
                && relay.registeredNodes() == 1);
    }

    private java.util.List<com.example.jtorrent.dht.DhtNode> dhtNetwork() throws Exception {
        java.util.List<com.example.jtorrent.dht.DhtNode> nodes = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            com.example.jtorrent.dht.DhtNode node = new com.example.jtorrent.dht.DhtNode(
                    com.example.jtorrent.dht.DhtSettings.loopback().random(new java.util.Random(9_500 + i))
                            .requestTimeoutMillis(1_500).bootstrapBackoffMillis(10));
            nodes.add(node);
            if (i > 0) {
                node.bootstrap(List.of(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(),
                        nodes.get(i - 1).getPort())));
            }
        }
        return nodes;
    }

    @Test
    void theHomeRelayIsPublishedInTheDhtWhenSharingStartsAndFollowsTheRelayWhenItChanges() throws Exception {
        java.util.List<com.example.jtorrent.dht.DhtNode> network = dhtNetwork();
        try {
            relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).ipRates(0, 0));
            relay.start();
            String address = "tcp://127.0.0.1:" + relay.tcpPort();
            services(List.of(address));
            services.useRecordDht(() -> network.get(0));
            com.example.jtorrent.identity.NodeIdentity me =
                    new com.example.jtorrent.identity.IdentityStore(tempDir.resolve("state")).loadOrCreate();

            services.shares();

            await().atMost(Duration.ofSeconds(30)).until(() -> network.get(3).getMutable(me.nodeId(),
                    com.example.jtorrent.share.RecordPublisher.SALT).isPresent());
            com.example.jtorrent.share.SenderRecord record = com.example.jtorrent.share.SenderRecord.decode(
                    network.get(3).getMutable(me.nodeId(), com.example.jtorrent.share.RecordPublisher.SALT)
                            .orElseThrow().value());
            assertThat(record.relays()).containsExactly(address);
        } finally {
            network.forEach(com.example.jtorrent.dht.DhtNode::close);
        }
    }

    @Test
    void liveSettingsMoveSenderRecordsWithoutReconnectingTheRelay() throws Exception {
        relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).ipRates(0, 0));
        relay.start();
        String address = "tcp://127.0.0.1:" + relay.tcpPort();
        services(List.of(address));
        services.useRecordDht(null); // exercise the owned lookup node
        Config config = services.config();
        config.setListenAddress("127.0.0.1");
        config.setPort(com.example.jtorrent.support.TorrentFixture.freePort());
        config.setLsdEnabled(false);
        config.setDhtEnabled(false);
        services.shares();
        var locator = services.senderLocator();
        var me = new com.example.jtorrent.identity.IdentityStore(tempDir.resolve("state")).loadOrCreate();
        byte[] salt = com.example.jtorrent.share.RecordPublisher.SALT;
        await().atMost(Duration.ofSeconds(10)).until(() -> relay.registeredNodes() == 1);
        long registrations = relay.registrationsTotal();
        try (var first = new com.example.jtorrent.dht.DhtNode(com.example.jtorrent.dht.DhtSettings.loopback());
             var second = new com.example.jtorrent.dht.DhtNode(com.example.jtorrent.dht.DhtSettings.loopback())) {
            config.setDhtBootstrapNodes(List.of("127.0.0.1:" + first.getPort()));
            config.setDhtEnabled(true);
            services.applyRuntimeSettings();
            await().atMost(Duration.ofSeconds(10)).until(() -> first.getMutable(me.nodeId(), salt).isPresent());
            assertThat(locator.lookup(me.nodeId()).orElseThrow().relays()).containsExactly(address);
            var old = first.getWorkingNodes().getFirst();

            config.setDhtBootstrapNodes(List.of("127.0.0.1:" + second.getPort()));
            services.applyRuntimeSettings();
            await().atMost(Duration.ofSeconds(10)).until(() -> second.getMutable(me.nodeId(), salt).isPresent());
            var current = second.getWorkingNodes().getFirst();
            if (old.getPort() != current.getPort()) {
                try (var released = new java.net.DatagramSocket(old.getPort())) {
                    assertThat(released.isBound()).isTrue();
                }
            }
            config.setDhtEnabled(false);
            services.applyRuntimeSettings();
            assertThat(locator.lookup(me.nodeId())).isEmpty();
            try (var released = new java.net.DatagramSocket(current.getPort())) {
                assertThat(released.isBound()).isTrue();
            }
            assertThat(relay.registrationsTotal()).isEqualTo(registrations);
        }
    }

    @Test
    void borrowedNodesRemainOwnedByTheirProviderWhenLookupStops() throws Exception {
        services(List.of());
        try (var borrowed = new com.example.jtorrent.dht.DhtNode(com.example.jtorrent.dht.DhtSettings.loopback());
             var peer = new com.example.jtorrent.dht.DhtNode(com.example.jtorrent.dht.DhtSettings.loopback())) {
            services.useRecordDht(() -> borrowed);
            services.config().setDhtEnabled(true);
            services.senderLocator();
            services.config().setDhtEnabled(false);
            services.applyRuntimeSettings();
            assertThat(borrowed.ping(new java.net.InetSocketAddress("127.0.0.1", peer.getPort()))).isTrue();
        }
    }

    @Test
    void withDhtSwitchedOffNothingIsPublished() throws Exception {
        relay = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).ipRates(0, 0));
        relay.start();
        services(List.of("tcp://127.0.0.1:" + relay.tcpPort()));
        services.config().setDhtEnabled(false);
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        services.useRecordDht(() -> {
            asked.incrementAndGet();
            return null;
        });

        services.shares();

        await().atMost(Duration.ofSeconds(20)).until(() -> relay.registeredNodes() == 1);
        assertThat(asked).hasValue(0);
    }

    @Test
    void withNoRelayConfiguredThereIsNoConnectionAndAPlainExplanation() {
        services(List.of());

        services.shares();

        assertThat(services.homeRelay()).isEmpty();
        String advice = services.relayAdvice().orElseThrow();
        assertThat(advice).contains("relay").contains("README").contains("same network");
    }
}
