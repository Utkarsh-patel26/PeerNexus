package com.example.jtorrent.net;

import static org.junit.jupiter.api.Assertions.*;

import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PeerTcpSourceTest {
  @ParameterizedTest
  @ValueSource(strings = {"", "localhost", "0.0.0.0", "::", "ff02::1", "224.0.0.1", "169.254.1.1", "256.1.1.1"})
  void invalidSourceNeverFallsBack(String value) throws Exception {
    var policy = new PeerTcpSource(value);
    assertTrue(policy.required());
    assertTrue(policy.problem("auto").contains("numeric"));
    try (var socket = policy.socket(false)) {
      assertThrows(BindException.class, () -> socket.connect(new InetSocketAddress("127.0.0.1", 1)));
    }
  }

  @Test
  void namedInterfaceRequiresSourceAndMatchesExactly() throws Exception {
    String name = java.net.NetworkInterface.getByInetAddress(InetAddress.getByName("127.0.0.1")).getName();
    assertNull(new PeerTcpSource("127.0.0.1", name).problem("tcp"));
    assertNotNull(new PeerTcpSource(null, name).problem("auto"));
    for (String other : new String[] {"", name + "-other"}) {
      var policy = new PeerTcpSource("127.0.0.1", other);
      assertTrue(policy.problem("tcp").contains("wrong interface"));
      for (boolean direct : new boolean[] {false, true}) {
        try (var client = policy.socket(direct)) {
          assertThrows(BindException.class, () -> client.connect(new InetSocketAddress("127.0.0.1", 1)));
        }
      }
    }
  }

  private static boolean allowed(String routes) throws Exception {
    return PeerTcpSource.hasExclusiveDefault(new java.io.BufferedReader(
        new java.io.StringReader("Iface Destination Gateway Flags RefCnt Use Metric Mask\n" + routes)), "vpn0");
  }

  @Test
  void routeLossAndUnexpectedRoutesFailClosed() throws Exception {
    String route = "vpn0\t00000000 00000000 0001 0 0 0 00000000\n";
    assertTrue(allowed(route));
    assertFalse(allowed(""));
    assertFalse(allowed(route.replace("0001", "0201")));
    assertFalse(allowed(route.replace("0001", "0000")));
    assertFalse(allowed(route.replace("0001", "oops")));
    assertFalse(allowed(route + route.replace("vpn0", "backup")));
    assertFalse(allowed(route + "truncated"));
    assertFalse(allowed(route.replace("00000000\n", "00FFFFFF\n")));
  }

  @Test
  void onlyUnsetAllowsUtp() {
    assertNull(new PeerTcpSource(null).problem("utp"));
    assertNotNull(new PeerTcpSource("127.0.0.1").problem("utp"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void bindsBeforeConnecting(boolean direct) throws Exception {
    var policy = new PeerTcpSource("127.0.0.1");
    var local = InetAddress.getByName("127.0.0.1");
    try (var socket = policy.socket(direct)) {
      assertThrows(BindException.class, () -> socket.connect(new InetSocketAddress("::1", 1), 1000));
    }
    try (var listener = new ServerSocket(0, 1, local);
         var client = policy.socket(direct)) {
      listener.setSoTimeout(2000);
      client.connect(listener.getLocalSocketAddress(), 2000);
      try (var remote = listener.accept()) {
        remote.setSoTimeout(2000);
        assertEquals(local, remote.getInetAddress());
        client.getOutputStream().write(42);
        assertEquals(42, remote.getInputStream().read());
      }
    }
  }
}
