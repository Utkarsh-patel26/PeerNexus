package com.example.jtorrent.network;

import com.example.jtorrent.core.PeriodicRunner;
import com.example.jtorrent.logging.Logger;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Opens the listening ports on the router: the TCP port peers connect to and the UDP port of the DHT. UPnP IGD is tried
 * first, then NAT-PMP, then PCP; the first method that grants the first mapping is used for all of them. The mappings are
 * renewed on the injected {@link PeriodicRunner} at half the lease and deleted on {@link #close()}.
 */
public final class PortMappingService implements AutoCloseable {

    private static final Logger logger = Logger.getLogger(PortMappingService.class);
    private static final String DESCRIPTION = "PeerNexus";

    /** Transport protocol of a mapped port. */
    public enum Protocol {
        TCP, UDP
    }

    /** A local port to open. */
    public record Mapping(int port, Protocol protocol) {
    }

    /** How a mapping was obtained. */
    public enum MappingMethod {
        UPNP, NAT_PMP, PCP
    }

    /** Result of {@link #start}: the external address and the external port of the first mapping, or an error. */
    public record MappingResult(boolean success, InetAddress externalAddress, int externalPort, String error) {
    }

    /**
     * Where the gateways are. {@link #system()} is the real network; tests point everything at fakes on loopback.
     *
     * @param ssdpAddress address the UPnP search is sent to
     * @param ssdpPort port the UPnP search is sent to
     * @param discoveryTimeoutMs how long to wait for a UPnP gateway to answer
     * @param httpTimeoutMs timeout of each request to the UPnP gateway
     * @param gateway finds the gateway address used for NAT-PMP and PCP
     * @param natPmpPort UDP port of the NAT-PMP gateway
     * @param pcpPort UDP port of the PCP server
     * @param requestTimeoutMs how long to wait for each NAT-PMP or PCP answer (each request is tried three times)
     */
    public record Endpoints(String ssdpAddress, int ssdpPort, int discoveryTimeoutMs, int httpTimeoutMs,
            Supplier<Optional<InetAddress>> gateway, int natPmpPort, int pcpPort, int requestTimeoutMs) {

        /**
         * The real network.
         *
         * @return endpoints for the default gateway
         */
        public static Endpoints system() {
            return new Endpoints("239.255.255.250", 1900, 3000, 5000, NatPmpManager::discoverGateway,
                    NatPmpManager.NAT_PMP_PORT, PcpManager.PCP_PORT, 3000);
        }
    }

    /** One way of talking to a gateway. */
    private interface Backend extends AutoCloseable {
        MappingMethod method();

        /** Ask for a mapping; the result carries the external port the gateway granted (0 = refused). */
        MappingResult map(Mapping mapping, Duration lease);

        void unmap(Mapping mapping);

        @Override
        void close();
    }

    private final Endpoints endpoints;
    private final PeriodicRunner runner;
    private final Duration lease;
    private Backend active;
    private final List<Mapping> mappings = new ArrayList<>();
    private Runnable cancelRenewal = () -> { };
    private volatile InetAddress externalAddress;

    /**
     * Create a service.
     *
     * @param endpoints where the gateways are
     * @param runner schedules the renewals
     * @param lease lease requested for every mapping
     */
    public PortMappingService(Endpoints endpoints, PeriodicRunner runner, Duration lease) {
        this.endpoints = endpoints;
        this.runner = runner;
        this.lease = lease;
    }

    /**
     * Map the ports, trying UPnP, NAT-PMP and PCP in that order. Blocks until a method answers or all have failed.
     *
     * @param ports ports to open
     * @return the first mapping's result
     */
    public synchronized MappingResult start(List<Mapping> ports) {
        if (ports.isEmpty() || active != null) {
            return new MappingResult(active != null, externalAddress, 0, active != null ? null : "No ports to map");
        }
        List<Supplier<Backend>> methods = List.of(this::upnp, this::natPmp, this::pcp);
        for (Supplier<Backend> candidate : methods) {
            Backend backend = candidate.get();
            if (backend == null) {
                continue;
            }
            MappingResult first = backend.map(ports.get(0), lease);
            if (!first.success()) {
                logger.info("%s did not map port %d: %s", backend.method(), ports.get(0).port(), first.error());
                backend.close();
                continue;
            }
            active = backend;
            mappings.add(ports.get(0));
            externalAddress = first.externalAddress();
            for (Mapping other : ports.subList(1, ports.size())) {
                if (backend.map(other, lease).success()) {
                    mappings.add(other);
                } else {
                    logger.warn("%s did not map %s port %d", backend.method(), other.protocol(), other.port());
                }
            }
            long renewMillis = Math.max(1000, lease.toMillis() / 2);
            cancelRenewal = runner.schedule(renewMillis, this::renew);
            logger.info("Mapped %d port(s) on the router with %s (external address %s)", mappings.size(),
                    backend.method(), externalAddress);
            return first;
        }
        return new MappingResult(false, null, 0, "No port mapping method answered (tried UPnP, NAT-PMP and PCP)");
    }

    private synchronized void renew() {
        if (active == null) {
            return;
        }
        for (Mapping mapping : mappings) {
            MappingResult result = active.map(mapping, lease);
            if (!result.success()) {
                logger.warn("Could not renew the %s mapping of port %d: %s", mapping.protocol(), mapping.port(),
                        result.error());
            }
        }
    }

    private Backend upnp() {
        UPnPManager upnp = new UPnPManager(endpoints.ssdpAddress(), endpoints.ssdpPort(), endpoints.discoveryTimeoutMs(),
                endpoints.httpTimeoutMs());
        if (!upnp.discoverGateway()) {
            return null;
        }
        return new Backend() {
            @Override
            public MappingMethod method() {
                return MappingMethod.UPNP;
            }

            @Override
            public MappingResult map(Mapping mapping, Duration leaseTime) {
                int external = upnp.addPortMapping(mapping.port(), mapping.port(), mapping.protocol().name(),
                        DESCRIPTION, (int) leaseTime.toSeconds());
                if (external == 0) {
                    return new MappingResult(false, null, 0, "The gateway refused the mapping");
                }
                return new MappingResult(true, parse(upnp.getExternalIPAddress()), external, null);
            }

            @Override
            public void unmap(Mapping mapping) {
                upnp.deletePortMapping(mapping.port(), mapping.protocol().name());
            }

            @Override
            public void close() {
                // nothing is held open
            }
        };
    }

    private static InetAddress parse(String address) {
        try {
            return address == null ? null : InetAddress.getByName(address);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private Backend natPmp() {
        Optional<InetAddress> gateway = endpoints.gateway().get();
        if (gateway.isEmpty()) {
            return null;
        }
        try {
            NatPmpManager manager = new NatPmpManager(gateway.get(), endpoints.natPmpPort(),
                    Duration.ofMillis(endpoints.requestTimeoutMs()));
            return new Backend() {
                @Override
                public MappingMethod method() {
                    return MappingMethod.NAT_PMP;
                }

                @Override
                public MappingResult map(Mapping mapping, Duration leaseTime) {
                    NatPmpManager.MappingResult result = manager.mapPort(protocol(mapping), mapping.port(),
                            mapping.port(), leaseTime).join();
                    if (!result.success()) {
                        return new MappingResult(false, null, 0,
                                result.error() != null ? result.error() : "No answer from the NAT-PMP gateway");
                    }
                    return new MappingResult(true, manager.getExternalAddress().join(), result.externalPort(), null);
                }

                @Override
                public void unmap(Mapping mapping) {
                    manager.unmapPort(protocol(mapping), mapping.port()).join();
                }

                @Override
                public void close() {
                    manager.close();
                }

                private NatPmpManager.Protocol protocol(Mapping mapping) {
                    return mapping.protocol() == Protocol.TCP ? NatPmpManager.Protocol.TCP
                            : NatPmpManager.Protocol.UDP;
                }
            };
        } catch (IOException e) {
            logger.warn("NAT-PMP is not available: %s", e.getMessage());
            return null;
        }
    }

    private Backend pcp() {
        Optional<InetAddress> gateway = endpoints.gateway().get();
        if (gateway.isEmpty()) {
            return null;
        }
        try {
            PcpManager manager = new PcpManager(gateway.get(), localAddressTowards(gateway.get(), endpoints.pcpPort()),
                    endpoints.pcpPort(), Duration.ofMillis(endpoints.requestTimeoutMs()));
            return new Backend() {
                @Override
                public MappingMethod method() {
                    return MappingMethod.PCP;
                }

                @Override
                public MappingResult map(Mapping mapping, Duration leaseTime) {
                    PcpManager.MappingResult result = manager.mapPort(protocol(mapping), mapping.port(), mapping.port(),
                            leaseTime).join();
                    return new MappingResult(result.success(), result.externalAddress(), result.externalPort(),
                            result.error());
                }

                @Override
                public void unmap(Mapping mapping) {
                    manager.unmapPort(protocol(mapping), mapping.port()).join();
                }

                @Override
                public void close() {
                    manager.close();
                }

                private PcpManager.Protocol protocol(Mapping mapping) {
                    return mapping.protocol() == Protocol.TCP ? PcpManager.Protocol.TCP : PcpManager.Protocol.UDP;
                }
            };
        } catch (IOException e) {
            logger.warn("PCP is not available: %s", e.getMessage());
            return null;
        }
    }

    private static InetAddress localAddressTowards(InetAddress gateway, int port) throws IOException {
        try (java.net.DatagramSocket probe = new java.net.DatagramSocket()) {
            probe.connect(gateway, port);
            return probe.getLocalAddress();
        }
    }

    /**
     * The method that holds the mappings.
     *
     * @return the method, empty when nothing is mapped
     */
    public synchronized Optional<MappingMethod> getActiveMethod() {
        return Optional.ofNullable(active).map(Backend::method);
    }

    /**
     * The address of the router as the Internet sees it.
     *
     * @return the address, empty when unknown
     */
    public Optional<InetAddress> getExternalAddress() {
        return Optional.ofNullable(externalAddress);
    }

    /** Stop renewing, delete every mapping and release the sockets. Safe to call twice. */
    @Override
    public synchronized void close() {
        cancelRenewal.run();
        cancelRenewal = () -> { };
        if (active == null) {
            return;
        }
        for (Mapping mapping : mappings) {
            try {
                active.unmap(mapping);
            } catch (RuntimeException e) {
                logger.warn("Could not delete the %s mapping of port %d: %s", mapping.protocol(), mapping.port(),
                        e.getMessage());
            }
        }
        active.close();
        active = null;
        mappings.clear();
        externalAddress = null;
    }
}
