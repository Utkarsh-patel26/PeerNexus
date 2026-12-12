package com.example.jtorrent.relay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class RelayEndpointTest {

  @Test
  void aTcpEndpointDefaultsToThePortTheRelayListensOn() {
    assertThat(RelayEndpoint.parse("tcp://relay.example.org")).isEqualTo(
        new RelayEndpoint("tcp", "relay.example.org", 7700, ""));
    assertThat(RelayEndpoint.parse("tcp://relay.example.org:9000").port()).isEqualTo(9000);
  }

  @Test
  void aSecureWebSocketDefaultsToPort443AndThePathSlashRelay() {
    assertThat(RelayEndpoint.parse("wss://relay.example.org")).isEqualTo(
        new RelayEndpoint("wss", "relay.example.org", 443, "/relay"));
    assertThat(RelayEndpoint.parse("wss://relay.example.org:8443/custom").path()).isEqualTo("/custom");
    assertThat(RelayEndpoint.parse("ws://127.0.0.1:8080").port()).isEqualTo(8080);
  }

  @Test
  void theHttpsFormOfALinkIsTheSameRelayOverSecureWebSocket() {
    assertThat(RelayEndpoint.parse("https://relay.example.org")).isEqualTo(
        RelayEndpoint.parse("wss://relay.example.org/relay"));
    assertThat(RelayEndpoint.parse("http://127.0.0.1:8080")).isEqualTo(RelayEndpoint.parse("ws://127.0.0.1:8080"));
  }

  @Test
  void aWebSocketRelayCanBeWrittenBackAsTheAddressThatGoesIntoALink() {
    assertThat(RelayEndpoint.parse("wss://relay.example.org").linkAddress()).contains(
        java.net.URI.create("https://relay.example.org"));
    assertThat(RelayEndpoint.parse("wss://relay.example.org:8443/relay").linkAddress()).contains(
        java.net.URI.create("https://relay.example.org:8443"));
    assertThat(RelayEndpoint.parse("ws://127.0.0.1:8080").linkAddress()).contains(
        java.net.URI.create("http://127.0.0.1:8080"));
    assertThat(RelayEndpoint.parse("tcp://relay.example.org").linkAddress()).as("a link cannot name a raw TCP relay")
        .isEmpty();
  }

  @Test
  void anIpv6LiteralKeepsItsBracketsOutOfTheHost() {
    RelayEndpoint endpoint = RelayEndpoint.parse("tcp://[2001:db8::1]:7700");
    assertThat(endpoint.host()).isEqualTo("2001:db8::1");
    assertThat(endpoint.port()).isEqualTo(7700);
  }

  @Test
  void anythingElseIsRefusedWithAReasonThatNamesTheProblem() {
    assertThatThrownBy(() -> RelayEndpoint.parse("ftp://relay.example.org")).isInstanceOf(
        IllegalArgumentException.class).hasMessageContaining("tcp://, ws:// or wss://");
    assertThatThrownBy(() -> RelayEndpoint.parse("tcp://")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> RelayEndpoint.parse("tcp://host:99999")).isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("port");
    assertThatThrownBy(() -> RelayEndpoint.parse("relay.example.org:7700")).isInstanceOf(
        IllegalArgumentException.class);
    assertThatThrownBy(() -> RelayEndpoint.parse(null)).isInstanceOf(IllegalArgumentException.class);
  }
}
