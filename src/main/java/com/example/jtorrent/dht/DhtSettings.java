package com.example.jtorrent.dht;

import com.example.jtorrent.core.PeriodicRunner;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.security.SecureRandom;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;

/**
 * Everything a {@link DhtNode} needs from its environment, so tests can inject a clock, a
 * seeded random generator and a loopback socket.
 */
public final class DhtSettings {

    /** Opens the UDP socket a node listens on. */
    @FunctionalInterface
    public interface SocketOpener {
        DatagramSocket open() throws SocketException;
    }

    static final long DEFAULT_REQUEST_TIMEOUT_MILLIS = 2_000;
    static final long[] DEFAULT_BOOTSTRAP_BACKOFF_MILLIS = {1_000, 2_000, 4_000, 8_000, 16_000};

    private LongSupplier clock = System::currentTimeMillis;
    private RandomGenerator random = new SecureRandom();
    private final SocketOpener socketOpener;
    private long requestTimeoutMillis = DEFAULT_REQUEST_TIMEOUT_MILLIS;
    private List<InetSocketAddress> fallbackBootstrap = DhtNode.getFallbackBootstrapNodes();
    private long[] bootstrapBackoffMillis = DEFAULT_BOOTSTRAP_BACKOFF_MILLIS.clone();
    private PeriodicRunner timer = PeriodicRunner.system();
    private java.nio.file.Path stateFile;
    private DhtBootstrap bootstrap;
    private com.example.jtorrent.utp.UdpPort sharedPort;

    private DhtSettings(SocketOpener socketOpener) {
        this.socketOpener = socketOpener;
    }

    /**
     * Production settings: listen on all interfaces on the given port.
     *
     * @param port UDP port (0 for any free port)
     * @return settings
     */
    public static DhtSettings onPort(int port) {
        return new DhtSettings(() -> new DatagramSocket(port));
    }

    /**
     * Listen on 127.0.0.1 on a free port and contact no public bootstrap node.
     *
     * @return settings for an isolated node
     */
    public static DhtSettings loopback() {
        return new DhtSettings(() -> new DatagramSocket(new InetSocketAddress(
                InetAddress.getLoopbackAddress(), 0))).fallbackBootstrap(List.of())
                .timer((periodMillis, task) -> () -> { });
    }

    /**
     * Runner for the periodic bucket refresh (inject the session's runner, or a manual one in tests).
     *
     * @param timer periodic runner
     * @return this
     */
    public DhtSettings timer(PeriodicRunner timer) {
        this.timer = timer;
        return this;
    }

    /**
     * File the node id and routing table are saved to on close and loaded from on start.
     *
     * @param stateFile state file (its directory is created on save)
     * @return this
     */
    public DhtSettings stateFile(java.nio.file.Path stateFile) {
        this.stateFile = stateFile;
        return this;
    }

    PeriodicRunner timer() {
        return timer;
    }

    java.nio.file.Path stateFile() {
        return bootstrap == null ? stateFile : bootstrap.stateFile(stateFile);
    }

    /** Capture the destinations once, before the node opens its socket and loads its cache. */
    public DhtSettings bootstrapNodes(List<String> entries) {
        bootstrap = new DhtBootstrap(entries);
        return this;
    }

    DhtBootstrap bootstrap() {
        return bootstrap;
    }

    public DhtSettings clock(LongSupplier clock) {
        this.clock = clock;
        return this;
    }

    public DhtSettings random(RandomGenerator random) {
        this.random = random;
        return this;
    }

    public DhtSettings requestTimeoutMillis(long millis) {
        this.requestTimeoutMillis = millis;
        return this;
    }

    public DhtSettings fallbackBootstrap(List<InetSocketAddress> nodes) {
        this.fallbackBootstrap = List.copyOf(nodes);
        return this;
    }

    public DhtSettings bootstrapBackoffMillis(long... delays) {
        this.bootstrapBackoffMillis = delays.clone();
        return this;
    }

    LongSupplier clock() {
        return clock;
    }

    RandomGenerator random() {
        return random;
    }

    SocketOpener socketOpener() {
        return socketOpener;
    }

    /**
     * Run on this UDP port, shared with uTP, instead of opening a socket (if no other node already runs on it).
     *
     * @param port the shared port
     * @return these settings
     */
    public DhtSettings sharing(com.example.jtorrent.utp.UdpPort port) {
        this.sharedPort = port;
        return this;
    }

    com.example.jtorrent.utp.UdpPort sharedPort() {
        return sharedPort;
    }

    long requestTimeoutMillis() {
        return requestTimeoutMillis;
    }

    List<InetSocketAddress> fallbackBootstrap() {
        return bootstrap != null && bootstrap.custom() ? List.of() : fallbackBootstrap;
    }

    long[] bootstrapBackoffMillis() {
        return bootstrapBackoffMillis.clone();
    }
}
