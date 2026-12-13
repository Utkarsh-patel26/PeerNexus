package com.example.jtorrent.net;

import com.example.jtorrent.relay.RelayEndpoint;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Runs the reachability check: asks the probes what they can see and hands the answers to the classifier. */
public final class NetworkDoctor {

  /** The parts of the check that touch the network; tests give fakes. */
  public interface Probes {
    /**
     * This computer's addresses.
     *
     * @return the addresses of every network interface
     */
    List<InetAddress> localAddresses();

    /**
     * The UDP port the observations are sent from.
     *
     * @return the local port
     */
    int localPort();

    /**
     * Ask each relay what address it sees datagrams from the local UDP port at.
     *
     * @param relays the relays to ask
     * @return one observation per relay that answered
     */
    List<NetworkClassifier.Observation> observe(List<RelayEndpoint> relays);

    /**
     * How a port was opened on the router (UPnP, NAT-PMP, PCP).
     *
     * @return the method, or empty
     */
    Optional<String> portMappingMethod();

    /**
     * The router's own outside address as the router reports it.
     *
     * @return the address, or empty
     */
    Optional<InetAddress> routerExternal();

    /**
     * How long a connection to a relay takes.
     *
     * @param relay the relay
     * @return milliseconds, or -1 when it did not answer
     */
    long latencyMillis(RelayEndpoint relay);
  }

  private static final int MAX_RELAYS = 3;

  private NetworkDoctor() {
  }

  /**
   * Run the check.
   *
   * @param relays the configured relays, best first
   * @param probes what can be observed
   * @return the report
   */
  public static NetworkReport run(List<RelayEndpoint> relays, Probes probes) {
    List<RelayEndpoint> asked = relays.size() > MAX_RELAYS ? relays.subList(0, MAX_RELAYS) : relays;
    String home = null;
    boolean reachable = false;
    long latency = -1;
    for (RelayEndpoint relay : asked) {
      long millis = probes.latencyMillis(relay);
      if (home == null) {
        home = relay.url();
        latency = millis;
        reachable = millis >= 0;
      } else if (!reachable && millis >= 0) {
        home = relay.url();
        latency = millis;
        reachable = true;
      }
    }
    List<NetworkClassifier.Observation> observed = new ArrayList<>(probes.observe(asked));
    return NetworkClassifier.classify(new NetworkClassifier.Facts(probes.localAddresses(), probes.localPort(), observed,
        probes.portMappingMethod(), probes.routerExternal(), home, reachable, latency));
  }
}
