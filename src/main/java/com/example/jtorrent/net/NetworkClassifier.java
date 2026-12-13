package com.example.jtorrent.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Turns what was observed about the connection into a {@link NetworkReport}; no network access of its own. */
public final class NetworkClassifier {

  /**
   * What one relay saw of a datagram sent from the shared UDP port.
   *
   * @param destination which relay (any text that tells destinations apart)
   * @param mapped the address and port the relay saw
   */
  public record Observation(String destination, InetSocketAddress mapped) {
  }

  /**
   * Everything the check observed.
   *
   * @param localAddresses this computer's addresses
   * @param localPort the UDP port the observations were sent from
   * @param observations what the relays saw, one per relay that answered
   * @param portMappingMethod how a router port was opened, or empty
   * @param routerExternal the router's own outside address as the router reports it (UPnP, NAT-PMP, PCP), or empty
   * @param relayEndpoint the home relay, or null when none is configured
   * @param relayReachable whether it answered
   * @param relayLatencyMillis how long it took, or -1
   */
  public record Facts(List<InetAddress> localAddresses, int localPort, List<Observation> observations,
      Optional<String> portMappingMethod, Optional<InetAddress> routerExternal, String relayEndpoint,
      boolean relayReachable, long relayLatencyMillis) {
  }

  private NetworkClassifier() {
  }

  /**
   * Classify.
   *
   * @param facts what was observed
   * @return the report
   */
  public static NetworkReport classify(Facts facts) {
    boolean ipv4 = false;
    boolean ipv6 = false;
    boolean sharedRangeLocal = false;
    for (InetAddress address : facts.localAddresses()) {
      if (address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isAnyLocalAddress()) {
        continue;
      }
      if (address instanceof Inet4Address) {
        ipv4 = true;
        sharedRangeLocal |= inSharedRange(address);
      } else if (address instanceof Inet6Address && isGlobal((Inet6Address) address)) {
        ipv6 = true;
      }
    }

    Set<String> publicAddresses = new LinkedHashSet<>();
    for (Observation observation : facts.observations()) {
      publicAddresses.add(show(observation.mapped()));
    }

    NetworkReport.Nat nat = natOf(facts);

    String cgnReason = null;
    if (sharedRangeLocal) {
      cgnReason = "this computer's own address is in 100.64.0.0/10, the range providers use for it";
    }
    if (cgnReason == null && facts.routerExternal().isPresent()
        && facts.routerExternal().get() instanceof Inet4Address outside) {
      if (inSharedRange(outside)) {
        cgnReason = "the router's outside address is " + outside.getHostAddress() + ", in 100.64.0.0/10";
      } else if (outside.isSiteLocalAddress()) {
        cgnReason = "the router's outside address is " + outside.getHostAddress()
            + ", a private address: another NAT sits in front of it";
      } else {
        for (Observation observation : facts.observations()) {
          if (cgnReason == null && !observation.mapped().getAddress().equals(outside)) {
            cgnReason = "the router says its outside address is " + outside.getHostAddress() + " but the relay sees "
                + observation.mapped().getAddress().getHostAddress() + ": another NAT sits in between";
          }
        }
      }
    }
    for (Observation observation : facts.observations()) {
      InetAddress seen = observation.mapped().getAddress();
      if (cgnReason == null && seen instanceof Inet4Address) {
        if (inSharedRange(seen)) {
          cgnReason = "the relay sees this connection at " + seen.getHostAddress() + ", in 100.64.0.0/10";
        } else if (seen.isSiteLocalAddress()) {
          cgnReason = "the relay sees this connection at a private address (" + seen.getHostAddress()
              + "): two routers in a row";
        }
      }
    }
    boolean carrierGrade = cgnReason != null;

    boolean mapped = facts.portMappingMethod().isPresent();
    boolean relayConfigured = facts.relayEndpoint() != null;
    List<String> advice = new ArrayList<>();

    NetworkReport.Outcome outcome;
    if (nat == NetworkReport.Nat.UNKNOWN && !mapped && !ipv6) {
      outcome = NetworkReport.Outcome.UNKNOWN;
    } else if (carrierGrade || nat == NetworkReport.Nat.SYMMETRIC) {
      outcome = ipv6 && !carrierGrade ? NetworkReport.Outcome.DIRECT_LIKELY : NetworkReport.Outcome.RELAY_MOSTLY;
      if (ipv6 && carrierGrade) {
        advice.add("IPv6 is available: peers that also have IPv6 can still connect directly");
      }
    } else if (nat == NetworkReport.Nat.NONE || mapped || ipv6
        || nat == NetworkReport.Nat.ENDPOINT_INDEPENDENT || nat == NetworkReport.Nat.UNDETERMINED) {
      outcome = NetworkReport.Outcome.DIRECT_LIKELY;
    } else {
      outcome = NetworkReport.Outcome.UNKNOWN;
    }

    if (!relayConfigured) {
      advice.add(outcome == NetworkReport.Outcome.RELAY_MOSTLY
          ? "No relay is configured and this connection needs one: set \"relays\" in config.json"
          : "No relay is configured: set \"relays\" in config.json so peers that cannot reach you directly still can");
    } else if (!facts.relayReachable()) {
      advice.add("The relay " + facts.relayEndpoint() + " did not answer: check its address and that its ports are open");
    }
    if (nat == NetworkReport.Nat.UNDETERMINED) {
      advice.add("Configure a second relay to find out whether the NAT is cone or symmetric");
    }
    if (!mapped && !carrierGrade && nat != NetworkReport.Nat.NONE && facts.localPort() > 0) {
      advice.add("Enable UPnP on the router or forward the listening port to improve direct connections");
    }

    return new NetworkReport(ipv4, ipv6, List.copyOf(publicAddresses), nat,
        distinctDestinations(facts.observations()), facts.portMappingMethod().orElse(null), carrierGrade, cgnReason,
        relayConfigured ? new NetworkReport.Relay(facts.relayEndpoint(), facts.relayReachable(),
            facts.relayLatencyMillis()) : null, outcome, List.copyOf(advice));
  }

  private static NetworkReport.Nat natOf(Facts facts) {
    List<Observation> seen = facts.observations();
    if (seen.isEmpty()) {
      return NetworkReport.Nat.UNKNOWN;
    }
    boolean noTranslation = true;
    for (Observation observation : seen) {
      boolean ours = facts.localAddresses().contains(observation.mapped().getAddress());
      noTranslation &= ours && observation.mapped().getPort() == facts.localPort();
    }
    if (noTranslation) {
      return NetworkReport.Nat.NONE;
    }
    if (distinctDestinations(seen) < 2) {
      return NetworkReport.Nat.UNDETERMINED;
    }
    Set<InetSocketAddress> endpoints = new LinkedHashSet<>();
    for (Observation observation : seen) {
      endpoints.add(observation.mapped());
    }
    return endpoints.size() == 1 ? NetworkReport.Nat.ENDPOINT_INDEPENDENT : NetworkReport.Nat.SYMMETRIC;
  }

  private static int distinctDestinations(List<Observation> observations) {
    Set<String> destinations = new LinkedHashSet<>();
    for (Observation observation : observations) {
      destinations.add(observation.destination());
    }
    return destinations.size();
  }

  private static String show(InetSocketAddress address) {
    String host = address.getAddress().getHostAddress();
    return (address.getAddress() instanceof Inet6Address ? "[" + host + "]" : host) + ":" + address.getPort();
  }

  private static boolean inSharedRange(InetAddress address) {
    byte[] bytes = address.getAddress();
    return bytes.length == 4 && (bytes[0] & 0xff) == 100 && (bytes[1] & 0xc0) == 64;
  }

  private static boolean isGlobal(Inet6Address address) {
    byte[] bytes = address.getAddress();
    boolean uniqueLocal = (bytes[0] & 0xfe) == 0xfc;
    return !uniqueLocal && !address.isLinkLocalAddress() && !address.isSiteLocalAddress()
        && !address.isMulticastAddress() && !address.isLoopbackAddress();
  }
}
