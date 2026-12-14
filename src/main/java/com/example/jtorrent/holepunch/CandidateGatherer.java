package com.example.jtorrent.holepunch;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Collects every address this node could be reached at, from the sockets the transfer will use: the addresses of its
 * interfaces, the address a relay sees its UDP port at, and the address of a router mapping.
 */
public final class CandidateGatherer {

  private final Supplier<List<InetAddress>> hostAddresses;
  private final IntSupplier port;
  private final Supplier<Optional<InetSocketAddress>> reflexive;
  private final Supplier<Optional<InetSocketAddress>> mapped;

  /**
   * Create a gatherer.
   *
   * @param hostAddresses the addresses of this machine's interfaces
   * @param port the port peers connect to (TCP and UDP use the same number)
   * @param reflexive the address a relay sees the UDP port at, if known
   * @param mapped the address a router forwards to this node, if a mapping exists
   */
  public CandidateGatherer(Supplier<List<InetAddress>> hostAddresses, IntSupplier port,
      Supplier<Optional<InetSocketAddress>> reflexive, Supplier<Optional<InetSocketAddress>> mapped) {
    this.hostAddresses = hostAddresses;
    this.port = port;
    this.reflexive = reflexive;
    this.mapped = mapped;
  }

  /**
   * Gather the candidates, best first, without repeats.
   *
   * @return at most {@link Candidate#MAX} candidates
   */
  public List<Candidate> gather() {
    List<Candidate> all = new ArrayList<>();
    mapped.get().ifPresent(a -> add(all, new Candidate(a, Candidate.Kind.MAPPED)));
    reflexive.get().ifPresent(a -> add(all, new Candidate(a, Candidate.Kind.REFLEXIVE)));
    int listenPort = port.getAsInt();
    for (InetAddress address : hostAddresses.get()) {
      add(all, new Candidate(new InetSocketAddress(address, listenPort), Candidate.Kind.HOST));
    }
    List<Candidate> ordered = Candidate.inOrderToTry(all);
    return ordered.subList(0, Math.min(Candidate.MAX, ordered.size()));
  }

  private static void add(List<Candidate> all, Candidate candidate) {
    if (all.stream().noneMatch(c -> c.address().equals(candidate.address()))) {
      all.add(candidate);
    }
  }

  /**
   * The addresses of this machine's up, non-loopback interfaces that a peer could use: IPv4 and IPv6, without
   * link-local addresses (they only work on one link and need a zone).
   *
   * @return the addresses
   */
  public static List<InetAddress> interfaceAddresses() {
    List<InetAddress> found = new ArrayList<>();
    try {
      for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
        if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) {
          continue;
        }
        for (InetAddress address : Collections.list(nif.getInetAddresses())) {
          if (address.isLinkLocalAddress() || address.isLoopbackAddress() || address.isAnyLocalAddress()
              || address.isMulticastAddress()) {
            continue;
          }
          if (address instanceof Inet4Address || address instanceof Inet6Address) {
            found.add(address);
          }
        }
      }
    } catch (java.net.SocketException e) {
      return List.of();
    }
    return found;
  }
}
