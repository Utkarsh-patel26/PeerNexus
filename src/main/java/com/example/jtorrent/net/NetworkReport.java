package com.example.jtorrent.net;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the reachability check found out about this computer's connection and what to expect from it.
 *
 * @param ipv4 whether this computer has a usable IPv4 address
 * @param ipv6 whether it has a global IPv6 address
 * @param publicAddresses the addresses other computers see this one at (as reported by the relay), in the form
 *     {@code host:port}
 * @param nat how the router maps this computer's UDP ports
 * @param mappingDestinations how many different destinations the mapping was checked against (1 cannot tell a cone
 *     NAT from a symmetric one)
 * @param portMappingMethod how a port was opened on the router ({@code UPNP}, {@code NAT_PMP}, {@code PCP}), or null
 * @param carrierGradeNat whether the connection is probably behind a provider-level NAT
 * @param carrierGradeReason why, when it is
 * @param relay the home relay, or null when none is configured
 * @param outcome what to expect
 * @param advice what to do about it, one line each
 */
public record NetworkReport(boolean ipv4, boolean ipv6, List<String> publicAddresses, Nat nat, int mappingDestinations,
    String portMappingMethod, boolean carrierGradeNat, String carrierGradeReason, Relay relay, Outcome outcome,
    List<String> advice) {

  /** How the router maps UDP ports. */
  public enum Nat {
    /** The computer's address is a public one: nothing is translated. */
    NONE("no NAT: this computer has a public address"),
    /** The same outside port is used whoever the destination is (cone): hole punching works against most peers. */
    ENDPOINT_INDEPENDENT("cone NAT (the same outside port for every destination)"),
    /** A new outside port for every destination (symmetric): hole punching fails against many peers. */
    SYMMETRIC("symmetric NAT (a different outside port for every destination)"),
    /** One destination was checked, so cone and symmetric cannot be told apart. */
    UNDETERMINED("NAT present; cone or symmetric could not be told (only one relay answered)"),
    /** No relay answered, so nothing is known. */
    UNKNOWN("unknown (no relay answered)");

    private final String description;

    Nat(String description) {
      this.description = description;
    }

    public String description() {
      return description;
    }
  }

  /** What to expect from connecting to other computers. */
  public enum Outcome {
    DIRECT_LIKELY("Direct connections likely"),
    RELAY_MOSTLY("Will use relay for most peers"),
    UNKNOWN("Could not tell");

    private final String text;

    Outcome(String text) {
      this.text = text;
    }

    public String text() {
      return text;
    }
  }

  /**
   * The relay this computer uses.
   *
   * @param endpoint the relay's address
   * @param reachable whether it answered
   * @param latencyMillis how long a connection to it took, or -1
   */
  public record Relay(String endpoint, boolean reachable, long latencyMillis) {
  }

  /**
   * The report as a JSON-ready tree.
   *
   * @return nested maps and lists
   */
  public Map<String, Object> toJson() {
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("ipv4", ipv4);
    json.put("ipv6", ipv6);
    json.put("publicAddresses", publicAddresses);
    json.put("nat", nat.name());
    json.put("natDescription", nat.description());
    json.put("mappingDestinations", mappingDestinations);
    json.put("portMapping", portMappingMethod);
    json.put("carrierGradeNat", carrierGradeNat);
    json.put("carrierGradeReason", carrierGradeReason);
    if (relay != null) {
      Map<String, Object> home = new LinkedHashMap<>();
      home.put("endpoint", relay.endpoint());
      home.put("reachable", relay.reachable());
      home.put("latencyMillis", relay.latencyMillis());
      json.put("relay", home);
    } else {
      json.put("relay", null);
    }
    json.put("outcome", outcome.name());
    json.put("outcomeText", outcome.text());
    json.put("advice", advice);
    return json;
  }

  /**
   * The report as text for a person.
   *
   * @return several lines
   */
  public String toText() {
    StringBuilder text = new StringBuilder();
    text.append("IPv4:            ").append(ipv4 ? "available" : "not available").append('\n');
    text.append("IPv6:            ").append(ipv6 ? "available (global address)" : "not available").append('\n');
    text.append("Public address:  ").append(publicAddresses.isEmpty() ? "unknown" : String.join(", ", publicAddresses))
        .append('\n');
    text.append("NAT:             ").append(nat.description()).append('\n');
    text.append("Port mapping:    ").append(portMappingMethod == null ? "not available (router did not open a port)"
        : "worked (" + portMappingMethod + ")").append('\n');
    text.append("Carrier-grade NAT: ").append(carrierGradeNat ? "likely (" + carrierGradeReason + ")" : "not detected")
        .append('\n');
    if (relay == null) {
      text.append("Relay:           none configured\n");
    } else {
      text.append("Relay:           ").append(relay.endpoint()).append(relay.reachable()
          ? " (reachable, " + relay.latencyMillis() + " ms)" : " (not reachable)").append('\n');
    }
    text.append('\n').append("Expected: ").append(outcome.text()).append('\n');
    for (String line : advice) {
      text.append("  - ").append(line).append('\n');
    }
    return text.toString();
  }
}
