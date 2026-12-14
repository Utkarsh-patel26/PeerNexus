package com.example.jtorrent.support.nat;

import com.example.jtorrent.net.DatagramLink;
import com.example.jtorrent.net.TcpDialer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * A small internet in memory. Nodes sit on the public network or behind a chain of {@link NatBox}es (one for a home
 * router, two for a home router behind a carrier's NAT, a firewall for IPv6). UDP datagrams and TCP connection
 * attempts travel through the devices' mapping and filter rules; loss and latency are configurable and random choices
 * come from the injected generator.
 */
public final class NatNetwork implements AutoCloseable {

    private final LongSupplier clockMillis;
    private final Random random;
    private final ScheduledExecutorService scheduler;
    private volatile double lossRate;
    private volatile long latencyMillis;
    private final Map<InetAddress, NatBox> boxByExternalIp = new ConcurrentHashMap<>();
    private final Map<InetAddress, Node> publiclyAddressed = new ConcurrentHashMap<>();
    private final List<Node> nodes = new CopyOnWriteArrayList<>();
    private final AtomicInteger datagramsDelivered = new AtomicInteger();
    private final AtomicInteger datagramsDropped = new AtomicInteger();

    /**
     * Create a network.
     *
     * @param clockMillis the time source the devices use
     * @param random decides loss
     * @param scheduler delivers delayed datagrams (may be null when latency stays 0)
     */
    public NatNetwork(LongSupplier clockMillis, Random random, ScheduledExecutorService scheduler) {
        this.clockMillis = clockMillis;
        this.random = random;
        this.scheduler = scheduler;
    }

    /** Fraction of datagrams lost, 0 to 1. */
    public NatNetwork loss(double rate) {
        this.lossRate = rate;
        return this;
    }

    /** One-way delay in milliseconds (needs a scheduler). */
    public NatNetwork latency(long millis) {
        this.latencyMillis = millis;
        return this;
    }

    public int delivered() {
        return datagramsDelivered.get();
    }

    public int dropped() {
        return datagramsDropped.get();
    }

    /**
     * Make a device and register its outer address.
     *
     * @param type how it maps and filters
     * @param externalIp its outer address
     * @return the device, to be configured and passed to {@link #node}
     */
    public NatBox nat(NatBox.Type type, String externalIp) {
        try {
            NatBox box = new NatBox(type, InetAddress.getByName(externalIp), clockMillis, random);
            if (type != NatBox.Type.IPV6_FIREWALL) {
                boxByExternalIp.put(box.externalIp(), box);
            }
            return box;
        } catch (java.net.UnknownHostException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * Put a host on the network.
     *
     * @param name for messages
     * @param address its own address: public if the chain is empty or a firewall, private otherwise
     * @param chain the devices between it and the public network, the one next to the host first
     * @return the node
     */
    public Node node(String name, String address, NatBox... chain) {
        try {
            Node node = new Node(name, InetAddress.getByName(address), List.of(chain));
            nodes.add(node);
            boolean publicAddress = chain.length == 0 || (chain.length == 1
                    && chain[0].type() == NatBox.Type.IPV6_FIREWALL);
            if (publicAddress) {
                publiclyAddressed.put(node.address, node);
            }
            return node;
        } catch (java.net.UnknownHostException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /** A host. */
    public final class Node {
        final String name;
        final InetAddress address;
        final List<NatBox> chain;
        private final Map<Integer, EmulatedLink> udp = new ConcurrentHashMap<>();
        private final Map<Integer, BlockingQueue<Socket>> listeners = new ConcurrentHashMap<>();
        private final List<PendingDial> dials = new CopyOnWriteArrayList<>();

        Node(String name, InetAddress address, List<NatBox> chain) {
            this.name = name;
            this.address = address;
            this.chain = chain;
        }

        @Override
        public String toString() {
            return name;
        }

        /**
         * The address this host has on its own network (private behind a NAT).
         *
         * @return the address
         */
        public InetAddress address() {
            return address;
        }

        /**
         * Bind a UDP port.
         *
         * @param port the port, or 0 for any free one
         * @return the link
         */
        public DatagramLink bindUdp(int port) {
            int chosen = port == 0 ? 20_000 + random.nextInt(20_000) : port;
            EmulatedLink link = new EmulatedLink(this, chosen);
            if (udp.putIfAbsent(chosen, link) != null) {
                throw new IllegalStateException(name + " already has UDP port " + chosen);
            }
            return link;
        }

        /**
         * Listen for TCP connections on a port.
         *
         * @param port the port
         * @return a queue of accepted sockets
         */
        public BlockingQueue<Socket> listenTcp(int port) {
            return listeners.computeIfAbsent(port, p -> new LinkedBlockingQueue<>());
        }

        /**
         * A way to open TCP connections from this node.
         *
         * @return the dialer
         */
        public TcpDialer dialer() {
            return (localPort, remote, timeoutMillis) -> dial(localPort, remote, timeoutMillis);
        }

        /**
         * A socket that connects through this node (for code that takes a socket factory).
         *
         * @param localPort the local port to leave from
         * @return an unconnected socket
         */
        public Socket socket(int localPort) {
            return new EmulatedSocket.Unconnected(dialer(), localPort);
        }

        /** The address of this node as peers on the public network see its UDP port, when known. */
        InetSocketAddress inside(int port) {
            return new InetSocketAddress(address, port);
        }

        private Socket dial(int localPort, InetSocketAddress remote, int timeoutMillis) throws IOException {
            PendingDial dial = new PendingDial(this, localPort, remote);
            dials.add(dial);
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            try {
                while (System.nanoTime() < deadline) {
                    dial.sendSyn();
                    try {
                        return dial.result.get(Math.min(100, Math.max(1, TimeUnit.NANOSECONDS.toMillis(
                                deadline - System.nanoTime()))), TimeUnit.MILLISECONDS);
                    } catch (java.util.concurrent.TimeoutException e) {
                        // retransmit the SYN, as TCP does
                    } catch (java.util.concurrent.ExecutionException e) {
                        throw new IOException(e.getCause());
                    }
                }
                throw new SocketTimeoutException(name + " could not connect to " + remote);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted", e);
            } finally {
                dials.remove(dial);
            }
        }
    }

    /** A connection attempt that is still being retransmitted. */
    private final class PendingDial {
        final Node node;
        final int localPort;
        final InetSocketAddress remote;
        final CompletableFuture<Socket> result = new CompletableFuture<>();
        volatile InetSocketAddress publicSource;

        PendingDial(Node node, int localPort, InetSocketAddress remote) {
            this.node = node;
            this.localPort = localPort;
            this.remote = remote;
        }

        void sendSyn() {
            InetSocketAddress source = sourceThrough(node, node.inside(localPort), remote);
            if (source == null) {
                return;
            }
            publicSource = source;
            Target target = resolve(remote, source);
            if (target == null) {
                datagramsDropped.incrementAndGet();
                return;
            }
            synArrived(target.node, target.port, source, this);
        }
    }

    private void completeBoth(PendingDial from, Node to, int toPort, InetSocketAddress fromPublic,
            PendingDial crossing) {
        // Two SYNs that cross arrive on two threads, each seeing the other's dial: only one connection may result, and
        // both ends must get the two halves of the same pair
        synchronized (connectLock) {
            if (from.result.isDone() || (crossing != null && crossing.result.isDone())) {
                return;
            }
            // the dialling side sees the address it dialled (for crossing dials the other node's address as seen from
            // outside, not its address inside its own network)
            InetSocketAddress seenByDialler = crossing != null ? from.remote : new InetSocketAddress(to.address, toPort);
            EmulatedSocket.Pair pair = EmulatedSocket.pair(fromPublic, seenByDialler,
                    from.node.inside(from.localPort), to.inside(toPort));
            if (crossing != null) {
                crossing.result.complete(pair.second());
                from.result.complete(pair.first());
            } else {
                BlockingQueue<Socket> queue = to.listeners.get(toPort);
                if (queue != null && from.result.complete(pair.first())) {
                    queue.add(pair.second());
                }
            }
        }
    }

    private final Object connectLock = new Object();

    private void synArrived(Node node, int port, InetSocketAddress from, PendingDial dial) {
        // a node that is listening accepts at once
        if (node.listeners.containsKey(port)) {
            completeBoth(dial, node, port, from, null);
            return;
        }
        // a node that is itself connecting to this address, from this port: the two SYNs crossed
        for (PendingDial mine : node.dials) {
            if (mine.localPort == port && from.equals(mine.remote) && mine.publicSource != null) {
                completeBoth(dial, node, port, from, mine);
                return;
            }
        }
        datagramsDropped.incrementAndGet();
    }

    /** Where a packet ends up: a node and its port. */
    private record Target(Node node, int port) {
    }

    /** Send through the sender's own devices; null when a device drops it (no hairpin). */
    private InetSocketAddress sourceThrough(Node sender, InetSocketAddress inside, InetSocketAddress destination) {
        InetSocketAddress address = inside;
        for (NatBox box : sender.chain) {
            if (destination.getAddress().equals(box.externalIp()) && !box.hairpins()) {
                return null;
            }
            address = box.outbound(address, destination);
        }
        return address;
    }

    /** Follow a packet addressed to a public address in through the devices; null when it is dropped. */
    private Target resolve(InetSocketAddress destination, InetSocketAddress from) {
        Node open = publiclyAddressed.get(destination.getAddress());
        if (open != null) {
            for (NatBox box : open.chain) {
                if (box.inbound(destination, from).isEmpty()) {
                    return null;
                }
            }
            return new Target(open, destination.getPort());
        }
        InetSocketAddress address = destination;
        NatBox innermost = null;
        for (int hops = 0; hops < 4; hops++) {
            NatBox box = boxByExternalIp.get(address.getAddress());
            if (box == null) {
                break;
            }
            address = box.inbound(address, from).orElse(null);
            if (address == null) {
                return null;
            }
            innermost = box;
            if (!boxByExternalIp.containsKey(address.getAddress())) {
                break;
            }
        }
        if (innermost == null) {
            return null;
        }
        for (Node node : nodes) {
            if (!node.chain.isEmpty() && node.chain.get(0) == innermost && node.address.equals(address.getAddress())) {
                return new Target(node, address.getPort());
            }
        }
        return null;
    }

    private void deliver(Node sender, int senderPort, InetSocketAddress to, byte[] data) {
        if (random.nextDouble() < lossRate) {
            datagramsDropped.incrementAndGet();
            return;
        }
        InetSocketAddress source = sourceThrough(sender, sender.inside(senderPort), to);
        if (source == null) {
            datagramsDropped.incrementAndGet();
            return;
        }
        Runnable arrive = () -> {
            Target target = resolve(to, source);
            EmulatedLink link = target == null ? null : target.node.udp.get(target.port);
            if (link == null) {
                datagramsDropped.incrementAndGet();
                return;
            }
            datagramsDelivered.incrementAndGet();
            link.inbox.add(new DatagramLink.Received(data.clone(), data.length, source));
        };
        if (latencyMillis > 0 && scheduler != null) {
            scheduler.schedule(arrive, latencyMillis, TimeUnit.MILLISECONDS);
        } else {
            arrive.run();
        }
    }

    /** A UDP port on a node. */
    private final class EmulatedLink implements DatagramLink {
        final Node node;
        final int port;
        final BlockingQueue<Received> inbox = new LinkedBlockingQueue<>();
        private final Received closedMarker = new Received(new byte[0], -1, null);
        private volatile boolean closed;

        EmulatedLink(Node node, int port) {
            this.node = node;
            this.port = port;
        }

        @Override
        public void send(byte[] data, InetSocketAddress to) throws IOException {
            if (closed) {
                throw new IOException("closed");
            }
            deliver(node, port, to, data);
        }

        @Override
        public Received receive() throws IOException {
            try {
                Received next = inbox.take();
                if (next == closedMarker) {
                    inbox.add(closedMarker);
                    return null;
                }
                return next;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }

        @Override
        public int localPort() {
            return port;
        }

        @Override
        public void close() {
            closed = true;
            node.udp.remove(port, this);
            inbox.add(closedMarker);
        }
    }

    @Override
    public void close() {
        for (Node node : nodes) {
            new ArrayList<>(node.udp.values()).forEach(EmulatedLink::close);
        }
    }
}
