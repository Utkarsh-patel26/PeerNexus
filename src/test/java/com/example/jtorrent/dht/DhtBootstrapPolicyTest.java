package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(15)
class DhtBootstrapPolicyTest {
  @Test
  void configuredNamesAreDeferredAndEquivalentEndpointsAreContactedOnce() {
    var bootstrap = new DhtBootstrap(List.of("localhost:80", "LOCALHOST:80", "[::1]:81", "::1:81",
        "127.0.0.1:82", "127.0.0.1:82", "broken"));
    assertThat(bootstrap.nodes()).hasSize(3);
    assertThat(bootstrap.nodes().getFirst().isUnresolved()).isTrue();
    assertThat(bootstrap.nodes().get(1).getAddress().isLoopbackAddress()).isTrue();
    assertThat(bootstrap.nodes().get(2).getPort()).isEqualTo(82);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "[]:1", "router:0", "router:65536", "router:-4", ":1", "host:abc",
      "http://host:80", "credential@host:80", "a..b:80", "127.0.0.999:10", "0.0.0.0:90", "[::]:90",
      "224.0.0.1:60", "a b:2", "localhost:1/path"})
  void invalidDestinationsAreRejectedBeforeResolution(String value) {
    assertThat(DhtBootstrap.parse(value)).isNull();
  }

  @Test
  void customAndEmptyListsNeverFallBackEvenIfEveryPrimaryIsUnavailable() throws Exception {
    try (var fallback = new DhtNode(DhtSettings.loopback());
         var silent = new java.net.DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1"))) {
      var address = new InetSocketAddress("127.0.0.1", fallback.getPort());
      for (List<String> entries : List.of(List.<String>of(), List.of("broken"), List.of("127.0.0.1:" + silent.getLocalPort()))) {
        var settings = DhtSettings.loopback().bootstrapNodes(entries).fallbackBootstrap(List.of(address))
            .requestTimeoutMillis(150).bootstrapBackoffMillis(new long[0]);
        try (var node = new DhtNode(settings)) {
          settings.bootstrapNodes(Config.getDefaultBootstrapNodes());
          assertThat(node.usesBootstrapNodes(entries)).isTrue();
          assertThat(node.bootstrapConfigured()).isFalse();
          assertThat(node.getWorkingNodes()).isEmpty();
          assertThat(fallback.getWorkingNodes()).isEmpty();
        }
      }
      var defaults = DhtSettings.loopback().bootstrapNodes(Config.getDefaultBootstrapNodes())
          .fallbackBootstrap(List.of(address));
      try (var node = new DhtNode(defaults)) {
        assertThat(node.bootstrap(List.of())).isTrue();
        assertThat(fallback.getWorkingNodes()).isNotEmpty();
      }
    }
  }

  @Test
  void cachesFollowTheirListAcrossRestartAndCannotBeRelabelled(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("dht.state");
    try (var target = new DhtNode(DhtSettings.loopback())) {
      var custom = List.of("127.0.0.1:" + target.getPort());
      var settings = DhtSettings.loopback().stateFile(file).bootstrapNodes(custom);
      Path customFile = settings.stateFile();
      assertThat(customFile).isNotEqualTo(file);
      try (var original = new DhtNode(settings)) {
        assertThat(original.bootstrapConfigured()).isTrue();
        settings.bootstrapNodes(List.of());
      }
      assertThat(Files.isRegularFile(customFile)).isTrue();
      assertThat(Files.exists(file)).isFalse();
      try (var other = new DhtNode(settings)) {
        assertThat(other.getWorkingNodes()).isEmpty();
      }
      try (var restored = new DhtNode(DhtSettings.loopback().stateFile(file).bootstrapNodes(custom))) {
        assertThat(restored.getWorkingNodes()).contains(new InetSocketAddress("127.0.0.1", target.getPort()));
      }
      assertThat(DhtSettings.onPort(0).bootstrapNodes(Config.getDefaultBootstrapNodes()).stateFile(file).stateFile())
          .isEqualTo(file);
    }
  }
}
