package com.example.jtorrent.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.net.Proxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TrackerProxyTest {
  @Test
  void onlyAnAbsentSettingUsesTheDefaultRoute() throws Exception {
    assertThat(TrackerProxy.parse(null)).isNull();
    for (String ip : new String[] {"127.0.0.1", "[::1]"}) {
      var proxy = TrackerProxy.parse("http://" + ip + ":3180/");
      assertThat(proxy.type()).isEqualTo(Proxy.Type.HTTP);
      var endpoint = (InetSocketAddress) proxy.address();
      assertThat(endpoint.getAddress().isLoopbackAddress()).isTrue();
      assertThat(endpoint.getPort()).isEqualTo(3180);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "http://localhost:8", "socks://127.0.0.1:9", "http://127.0.0.1",
      "http://127.0.0.1:0", "http://127.0.0.1:65536", "http://[::]:80", "http://224.0.0.1:80",
      "http://secret@127.0.0.1:80", "http://127.0.0.1:80/secret", "http://127.0.0.1:80?secret",
      "http://127.0.0.1:80#secret", "http://[secret"})
  void invalidProxyDoesNotSelectDirectOrExposeInput(String setting) {
    assertThatThrownBy(() -> TrackerProxy.parse(setting)).isInstanceOf(TrackerException.class)
        .hasMessageContaining("PEERNEXUS_TRACKER_PROXY").hasMessageNotContaining("secret").hasNoCause();
  }
}
