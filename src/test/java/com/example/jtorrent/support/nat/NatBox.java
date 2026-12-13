package com.example.jtorrent.support.nat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * One NAT or firewall device between a private network and the next one out. All time comes from the injected clock
 * and all randomness from the injected generator, so a test replays exactly.
 */
public final class NatBox {

    /** How the device maps and filters. */
    public enum Type {
        /** One mapping per inside address; anyone may send to the mapped port. */
        FULL_CONE,
        /** One mapping per inside address; only addresses the inside host has sent to may reply (any port). */
        ADDRESS_RESTRICTED,
        /** One mapping per inside address; only the exact address and port sent to may reply. */
        PORT_RESTRICTED,
        /** A new mapping for every destination; only that destination may reply. */
        SYMMETRIC,
        /** No translation: a stateful firewall that lets back only what the inside host sent to (IPv6). */
        IPV6_FIREWALL
    }

    /** How external ports are picked. */
    public enum Allocation {
        /** The inside port if it is free (most home routers), otherwise the next one up. */
        PRESERVING,
        /** The next port up from the first one. */
        SEQUENTIAL,
        /** Any free port. */
        RANDOM
    }

    private static final class Mapping {
        final InetSocketAddress inside;
        final InetSocketAddress onlyDestination;
        final int externalPort;
        long lastUsed;
        final Set<InetSocketAddress> sentTo = new HashSet<>();

        Mapping(InetSocketAddress inside, InetSocketAddress onlyDestination, int externalPort, long now) {
            this.inside = inside;
            this.onlyDestination = onlyDestination;
            this.externalPort = externalPort;
            this.lastUsed = now;
        }
    }

    private final Type type;
    private final InetAddress externalIp;
    private final LongSupplier clockMillis;
    private final Random random;
    private long timeoutMillis = 120_000;
    private Allocation allocation = Allocation.SEQUENTIAL;
    private boolean hairpin;
    private int nextPort = 40_000;
    private final Map<String, Mapping> byInside = new HashMap<>();
    private final Map<Integer, Mapping> byExternalPort = new HashMap<>();

    /**
     * Create a device.
     *
     * @param type how it maps and filters
     * @param externalIp the address it has on the outer side
     * @param clockMillis the time source
     * @param random picks random ports
     */
    public NatBox(Type type, InetAddress externalIp, LongSupplier clockMillis, Random random) {
        this.type = type;
        this.externalIp = externalIp;
        this.clockMillis = clockMillis;
        this.random = random;
    }

    /** How long an idle mapping lasts. */
    public NatBox timeout(long millis) {
        this.timeoutMillis = millis;
        return this;
    }

    /** How external ports are picked. */
    public NatBox allocation(Allocation allocation) {
        this.allocation = allocation;
        return this;
    }

    /** Whether inside hosts can reach each other through the external address. */
    public NatBox hairpin(boolean on) {
        this.hairpin = on;
        return this;
    }

    public Type type() {
        return type;
    }

    public InetAddress externalIp() {
        return externalIp;
    }

    public boolean hairpins() {
        return hairpin;
    }

    /**
     * A packet leaves: find or make its mapping, remember where it went, and give the address it appears to come from.
     *
     * @param inside the sender's address on the inside
     * @param destination where the packet goes
     * @return the source address as the next network sees it
     */
    public synchronized InetSocketAddress outbound(InetSocketAddress inside, InetSocketAddress destination) {
        long now = clockMillis.getAsLong();
        String key = type == Type.SYMMETRIC ? inside + ">" + destination : inside.toString();
        Mapping mapping = byInside.get(key);
        if (mapping != null && now - mapping.lastUsed > timeoutMillis) {
            forget(key, mapping);
            mapping = null;
        }
        if (mapping == null) {
            int port = type == Type.IPV6_FIREWALL ? inside.getPort() : pickPort(inside);
            mapping = new Mapping(inside, type == Type.SYMMETRIC ? destination : null, port, now);
            byInside.put(key, mapping);
            byExternalPort.put(type == Type.IPV6_FIREWALL ? keyPort(inside) : port, mapping);
        }
        mapping.lastUsed = now;
        mapping.sentTo.add(destination);
        return type == Type.IPV6_FIREWALL ? inside : new InetSocketAddress(externalIp, mapping.externalPort);
    }

    /**
     * A packet arrives at the outer side.
     *
     * @param destination the address it was sent to (this device's external address and a mapped port)
     * @param from where it comes from
     * @return the inside address it is passed to, or empty if the device drops it
     */
    public synchronized Optional<InetSocketAddress> inbound(InetSocketAddress destination, InetSocketAddress from) {
        long now = clockMillis.getAsLong();
        int port = type == Type.IPV6_FIREWALL ? keyPort(destination) : destination.getPort();
        Mapping mapping = byExternalPort.get(port);
        if (mapping == null) {
            return Optional.empty();
        }
        if (now - mapping.lastUsed > timeoutMillis) {
            forget(type == Type.SYMMETRIC ? mapping.inside + ">" + mapping.onlyDestination : mapping.inside.toString(),
                    mapping);
            return Optional.empty();
        }
        boolean allowed = switch (type) {
            case FULL_CONE -> true;
            case ADDRESS_RESTRICTED -> mapping.sentTo.stream().anyMatch(a -> a.getAddress().equals(from.getAddress()));
            case PORT_RESTRICTED, IPV6_FIREWALL -> mapping.sentTo.contains(from);
            case SYMMETRIC -> from.equals(mapping.onlyDestination);
        };
        return allowed ? Optional.of(mapping.inside) : Optional.empty();
    }

    /** Number of live mappings (expired ones are counted until they are touched). */
    public synchronized int mappingCount() {
        return byInside.size();
    }

    private static int keyPort(InetSocketAddress address) {
        return address.getPort();
    }

    private void forget(String key, Mapping mapping) {
        byInside.remove(key);
        byExternalPort.remove(type == Type.IPV6_FIREWALL ? keyPort(mapping.inside) : mapping.externalPort);
    }

    private int pickPort(InetSocketAddress inside) {
        if (allocation == Allocation.PRESERVING && !byExternalPort.containsKey(inside.getPort())) {
            return inside.getPort();
        }
        if (allocation != Allocation.RANDOM) {
            while (byExternalPort.containsKey(nextPort)) {
                nextPort++;
            }
            return nextPort++;
        }
        int port;
        do {
            port = 1024 + random.nextInt(65_535 - 1024);
        } while (byExternalPort.containsKey(port));
        return port;
    }
}
