package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.identity.NodeIdentity;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HomeRelayTest {

    private static final Duration LONG = Duration.ofSeconds(15);

    @TempDir
    Path tempDir;

    private final List<RelayServer> servers = new ArrayList<>();
    private final List<AutoCloseable> open = new ArrayList<>();
    private final Map<RelayEndpoint, Long> latency = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<String> events = new CopyOnWriteArrayList<>();
    private HomeRelay home;
    private NodeIdentity me;
    private final RelayTestSupport.Acceptor mine = new RelayTestSupport.Acceptor();

    @AfterEach
    void tearDown() throws Exception {
        if (home != null) {
            home.close();
        }
        for (AutoCloseable closeable : open) {
            closeable.close();
        }
        for (RelayServer server : servers) {
            server.close();
        }
    }

    private RelayServer relay() throws Exception {
        RelayServer server = RelayTestSupport.started(RelayConfig.defaults().ipRates(0, 0));
        servers.add(server);
        return server;
    }

    private RelayEndpoint endpoint(RelayServer server, long probeMillis) {
        RelayEndpoint endpoint = RelayEndpoint.parse("tcp://127.0.0.1:" + server.tcpPort());
        latency.put(endpoint, probeMillis * 1_000_000);
        return endpoint;
    }

    private HomeRelay.Options options() {
        return new HomeRelay.Options().prober(endpoint -> latency.getOrDefault(endpoint, Long.MAX_VALUE))
                .backoff(new Backoff(20, 200, new Random(1))).recheckMillis(3_600_000).avoidMillis(60_000)
                .listener(new HomeRelay.Listener() {
                    @Override
                    public void connected(RelayEndpoint endpoint, RelayClient client) {
                        events.add("connected " + endpoint.port());
                    }

                    @Override
                    public void disconnected(RelayEndpoint endpoint) {
                        events.add("disconnected " + endpoint.port());
                    }
                });
    }

    private HomeRelay home(List<RelayEndpoint> endpoints) throws Exception {
        me = RelayTestSupport.identity(tempDir, "me");
        home = new HomeRelay(endpoints, me, mine, options());
        home.start();
        return home;
    }

    /** Another node, registered on the given relay, asks to be connected to this node. */
    private void assertReachableThrough(RelayServer server) throws Exception {
        RelayClient other = RelayClient.connect(RelayTestSupport.address(server),
                RelayTestSupport.identity(tempDir, "other" + server.tcpPort()), new RelayTestSupport.Acceptor());
        open.add(other);
        RelaySession session = other.open(me.nodeId(), new byte[32], Duration.ofSeconds(10));
        assertThat(session).isNotNull();
        assertThat(mine.sessions.poll(10, TimeUnit.SECONDS)).isNotNull();
    }

    @Test
    void theHomeRelayIsTheOneThatAnswersFastest() throws Exception {
        RelayServer far = relay();
        RelayServer near = relay();

        home(List.of(endpoint(far, 80), endpoint(near, 5)));

        await().atMost(LONG).until(() -> home.endpoint().isPresent());
        assertThat(home.endpoint().get().port()).isEqualTo(near.tcpPort());
        assertThat(near.registeredNodes()).isEqualTo(1);
        assertThat(far.registeredNodes()).isZero();
        assertReachableThrough(near);
    }

    @Test
    void anUnreachableRelayIsSkippedAndABackupIsUsed() throws Exception {
        RelayServer backup = relay();
        int nothingListensHere;
        try (ServerSocket probe = new ServerSocket(0)) {
            nothingListensHere = probe.getLocalPort();
        }
        RelayEndpoint dead = RelayEndpoint.parse("tcp://127.0.0.1:" + nothingListensHere);
        latency.put(dead, 1_000_000L);

        home(List.of(dead, endpoint(backup, 50)));

        await().atMost(LONG).until(() -> home.endpoint().isPresent());
        assertThat(home.endpoint().get().port()).isEqualTo(backup.tcpPort());
        assertThat(backup.registeredNodes()).isEqualTo(1);
    }

    @Test
    void whenTheRelayAsksNodesToLeaveTheNodeRegistersWithTheBackupAtOnce() throws Exception {
        RelayServer preferred = relay();
        RelayServer backup = relay();
        home(List.of(endpoint(preferred, 5), endpoint(backup, 50)));
        await().atMost(LONG).until(() -> home.endpoint().isPresent()
                && home.endpoint().get().port() == preferred.tcpPort());

        preferred.shutdownGracefully();

        await().atMost(LONG).until(() -> home.endpoint().isPresent()
                && home.endpoint().get().port() == backup.tcpPort());
        assertThat(backup.registeredNodes()).isEqualTo(1);
        assertThat(events).containsSubsequence("connected " + preferred.tcpPort(),
                "disconnected " + preferred.tcpPort(), "connected " + backup.tcpPort());
        assertReachableThrough(backup);
    }

    @Test
    void aRelayThatDiesWithoutWarningIsReplacedByTheBackupToo() throws Exception {
        RelayServer preferred = relay();
        RelayServer backup = relay();
        home(List.of(endpoint(preferred, 5), endpoint(backup, 50)));
        await().atMost(LONG).until(() -> home.endpoint().isPresent());

        preferred.close();

        await().atMost(LONG).until(() -> home.endpoint().isPresent()
                && home.endpoint().get().port() == backup.tcpPort());
        assertReachableThrough(backup);
    }

    @Test
    void withNoRelayUpTheNodeKeepsTryingAndRegistersWhenOneAppears() throws Exception {
        int port;
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        RelayEndpoint later = RelayEndpoint.parse("tcp://127.0.0.1:" + port);
        latency.put(later, 1_000_000L);
        home(List.of(later));
        assertThat(home.endpoint()).isEmpty();

        RelayServer appears = new RelayServer(RelayConfig.defaults().bindAddress("127.0.0.1").ports(port, 0, 0)
                .ipRates(0, 0));
        servers.add(appears);
        appears.start();

        await().atMost(LONG).until(() -> home.endpoint().isPresent());
        assertThat(appears.registeredNodes()).isEqualTo(1);
    }

    @Test
    void aNetworkChangeMakesTheNodeRegisterAgainSoTheRelaySeesItsNewAddress() throws Exception {
        RelayServer relay = relay();
        home(List.of(endpoint(relay, 5)));
        await().atMost(LONG).until(() -> home.endpoint().isPresent());
        long before = relay.registrationsTotal();

        home.networkChanged();

        await().atMost(LONG).until(() -> relay.registrationsTotal() == before + 1 && home.endpoint().isPresent());
        assertThat(relay.registeredNodes()).isEqualTo(1);
        assertReachableThrough(relay);
    }

    @Test
    void aClearlyFasterRelayTakesOverAtTheNextCheckButASlightlyFasterOneDoesNot() throws Exception {
        RelayServer first = relay();
        RelayServer second = relay();
        RelayEndpoint a = endpoint(first, 40);
        RelayEndpoint b = endpoint(second, 60);
        home(List.of(a, b));
        await().atMost(LONG).until(() -> home.endpoint().isPresent());
        assertThat(home.endpoint().get()).isEqualTo(a);

        latency.put(b, 35_000_000L);
        home.recheck();
        assertThat(home.endpoint().get()).as("35 ms against 40 ms is not worth moving for").isEqualTo(a);

        latency.put(b, 5_000_000L);
        home.recheck();

        await().atMost(LONG).until(() -> home.endpoint().isPresent() && home.endpoint().get().equals(b));
        await().atMost(LONG).until(() -> first.registeredNodes() == 0 && second.registeredNodes() == 1);
    }

    @Test
    void closingLeavesNoRegistrationBehind() throws Exception {
        RelayServer relay = relay();
        home(List.of(endpoint(relay, 5)));
        await().atMost(LONG).until(() -> relay.registeredNodes() == 1);

        home.close();

        await().atMost(LONG).until(() -> relay.registeredNodes() == 0);
        assertThat(home.endpoint()).isEmpty();
        assertThat(new InetSocketAddress("127.0.0.1", relay.tcpPort())).isNotNull();
    }
}
