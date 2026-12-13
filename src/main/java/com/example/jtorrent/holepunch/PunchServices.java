package com.example.jtorrent.holepunch;

import com.example.jtorrent.relay.RelayEndpoint;
import com.example.jtorrent.utp.UdpPort;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Builds the {@link PunchService} of a node from the pieces every front end has. */
public final class PunchServices {

  private static final long REFLEXIVE_REFRESH_NANOS = 60_000_000_000L;

  private PunchServices() {
  }

  /**
   * Create the service.
   *
   * @param transport the {@code transport} setting: {@code auto}, {@code tcp} (TCP only) or {@code utp} (UDP only)
   * @param udp gives the shared UDP port, or null while it is not open
   * @param tcpPort the port this node accepts TCP connections on
   * @param relays the relays whose UDP port reports this node's public address (the first is asked)
   * @param addresses this machine's addresses
   * @return the service
   */
  public static PunchService create(String transport, Supplier<UdpPort> udp, IntSupplier tcpPort,
      List<RelayEndpoint> relays, Supplier<List<InetAddress>> addresses) {
    long[] cachedAt = {0};
    java.util.concurrent.atomic.AtomicReference<Optional<InetSocketAddress>> cached =
        new java.util.concurrent.atomic.AtomicReference<>(Optional.empty());
    Supplier<Optional<InetSocketAddress>> reflexive = () -> {
      UdpPort port = udp.get();
      if (port == null || relays.isEmpty()) {
        return Optional.empty();
      }
      synchronized (cachedAt) {
        if (cached.get().isEmpty() || System.nanoTime() - cachedAt[0] > REFLEXIVE_REFRESH_NANOS) {
          RelayEndpoint relay = relays.get(0);
          cached.set(Reflexive.discover(port, new InetSocketAddress(relay.host(), relay.udpPort()),
              Duration.ofSeconds(3)));
          cachedAt[0] = System.nanoTime();
        }
        return cached.get();
      }
    };
    CandidateGatherer gatherer = new CandidateGatherer(addresses, tcpPort, reflexive, Optional::empty);
    Supplier<UdpPort> usable = () -> "tcp".equals(transport) ? null : udp.get();
    IntSupplier tcp = () -> "utp".equals(transport) ? 0 : tcpPort.getAsInt();
    return new PunchService(usable, tcp, gatherer::gather, System::nanoTime, new SecureRandom(),
        PunchService.PUNCH_TIME);
  }
}
