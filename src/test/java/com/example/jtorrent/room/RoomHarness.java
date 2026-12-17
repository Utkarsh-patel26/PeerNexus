package com.example.jtorrent.room;

import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.relay.RelayClient;
import com.example.jtorrent.relay.RelayConfig;
import com.example.jtorrent.relay.RelayServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.awaitility.Awaitility;

/** A relay on the loopback address and nodes that reach each other through it. */
public final class RoomHarness implements AutoCloseable {

    public static final Duration WAIT = Duration.ofSeconds(20);

    final RelayServer relay;
    private final Path dir;
    private final List<Node> nodes = new CopyOnWriteArrayList<>();

    public RoomHarness(Path dir) throws IOException {
        this(dir, RelayConfig.defaults().bindAddress("127.0.0.1").ports(0, 0, 0).ipRates(0, 0));
    }

    /** A harness around a relay the caller made (and started); closing the harness closes it. */
    public RoomHarness(Path dir, RelayServer started) {
        this.dir = dir;
        this.relay = started;
    }

    /** A harness whose relay has the given settings. */
    public RoomHarness(Path dir, RelayConfig config) throws IOException {
        this.dir = dir;
        relay = new RelayServer(config);
        relay.start();
    }

    /** Small times, so that losing a host is noticed in a second or two. */
    public static RoomOptions options() {
        return RoomOptions.defaults().heartbeatMillis(100).awayGraceMillis(3_000).hostRetryMillis(700)
                .retryPauseMillis(40).timeouts(3_000, 3_000).rate(5, 10).maxMembers(8);
    }

    public URI relayUri() {
        return URI.create("http://127.0.0.1:" + relay.httpPort());
    }

    public Node node(String name) throws IOException {
        Node node = new Node(name, dir.resolve("node-" + nodes.size()));
        nodes.add(node);
        return node;
    }

    @Override
    public void close() {
        for (Node node : nodes) {
            node.close();
        }
        relay.close();
    }

    /** One computer: an identity, a connection to the relay and a transport that remembers its links. */
    public final class Node implements AutoCloseable {
        public final String name;
        public final NodeIdentity identity;
        public final RecordingTransport transport;
        private final AtomicReference<RelayClient> client = new AtomicReference<>();
        public Room room;

        private Node(String name, Path stateDir) throws IOException {
            this.name = name;
            Files.createDirectories(stateDir);
            this.identity = new IdentityStore(stateDir).loadOrCreate();
            RelayRoomTransport inner = new RelayRoomTransport(client::get, identity);
            this.transport = new RecordingTransport(inner);
            client.set(RelayClient.connect(new InetSocketAddress("127.0.0.1", relay.tcpPort()), identity,
                    inner.incoming()));
        }

        public Room create() {
            room = Room.create(identity, name, "Test room", List.of(relayUri()), transport, options());
            return room;
        }

        public Room join(RoomLink link) {
            room = Room.join(link, identity, name, transport, options());
            return room;
        }

        /** The computer vanishes: its relay connection and every connection of the room end, with no goodbye. */
        public void crash() {
            RelayClient relayClient = client.get();
            if (relayClient != null) {
                relayClient.close();
            }
            transport.dropLinks();
        }

        @Override
        public void close() {
            if (room != null) {
                room.leave();
            }
            RelayClient relayClient = client.get();
            if (relayClient != null) {
                relayClient.close();
            }
            transport.close();
        }
    }

    /** Collects what a room reports. */
    public static final class Events implements RoomListener {
        public final List<RoomEvent> all = new CopyOnWriteArrayList<>();

        @Override
        public void onEvent(RoomEvent event) {
            all.add(event);
        }

        public <T extends RoomEvent> List<T> of(Class<T> type) {
            return all.stream().filter(type::isInstance).map(type::cast).toList();
        }

        public <T extends RoomEvent> T await(Class<T> type, Predicate<T> test) {
            Awaitility.await().atMost(WAIT).alias("a " + type.getSimpleName() + "; the events so far: " + all)
                    .until(() -> of(type).stream().anyMatch(test));
            return of(type).stream().filter(test).findFirst().orElseThrow();
        }
    }

    /** Delegates to another transport and keeps the links it makes, so that a test can cut them. */
    public static final class RecordingTransport implements RoomTransport {
        private final RoomTransport inner;
        private final List<Link> links = new CopyOnWriteArrayList<>();

        RecordingTransport(RoomTransport inner) {
            this.inner = inner;
        }

        @Override
        public Link dial(byte[] nodeId, byte[] roomTag, Duration timeout) throws IOException {
            Link link = inner.dial(nodeId, roomTag, timeout);
            links.add(link);
            return link;
        }

        @Override
        public void listen(byte[] roomTag, Acceptor acceptor) {
            inner.listen(roomTag, link -> {
                links.add(link);
                acceptor.accepted(link);
            });
        }

        @Override
        public void unlisten(byte[] roomTag) {
            inner.unlisten(roomTag);
        }

        @Override
        public boolean isReady() {
            return inner.isReady();
        }

        public void dropLinks() {
            links.forEach(Link::close);
        }

        @Override
        public void close() {
            dropLinks();
            inner.close();
        }
    }
}
