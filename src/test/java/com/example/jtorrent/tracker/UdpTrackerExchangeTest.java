package com.example.jtorrent.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(12)
class UdpTrackerExchangeTest {
  private static DatagramSocket listener() throws IOException {
    var socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
    socket.setSoTimeout(3000);
    return socket;
  }

  private static UdpTrackerClient client(DatagramSocket server) {
    return new UdpTrackerClient(URI.create("udp://127.0.0.1:" + server.getLocalPort() + "/announce"));
  }

  private static FutureTask<AnnounceResponse> task(UdpTrackerClient client) {
    return new FutureTask<>(() -> client.announce(new AnnounceRequest(new byte[20], new byte[20], 6881,
        0, 0, 4, AnnounceRequest.Event.STARTED)));
  }

  private static DatagramPacket receive(DatagramSocket server) throws IOException {
    var packet = new DatagramPacket(new byte[128], 128);
    server.receive(packet);
    return packet;
  }

  private static void reply(DatagramSocket socket, DatagramPacket request, ByteBuffer bytes) throws IOException {
    socket.send(new DatagramPacket(bytes.array(), bytes.position(), request.getSocketAddress()));
  }

  private static int transaction(DatagramPacket packet) {
    return ByteBuffer.wrap(packet.getData()).getInt(12);
  }

  @Test
  void eachSocketNegotiatesItsOwnIdAndIgnoresOtherSourcesAndTransactions() throws Exception {
    try (var server = listener(); var other = listener(); var client = client(server)) {
      for (long id : new long[] {35, 77}) {
        var result = task(client);
        Thread.ofPlatform().daemon().start(result);
        var connect = receive(server);
        assertThat(connect.getLength()).isEqualTo(16);
        int tx = transaction(connect);
        reply(other, connect, ByteBuffer.allocate(16).putInt(0).putInt(tx).putLong(999));
        reply(server, connect, ByteBuffer.allocate(4).putInt(0));
        reply(server, connect, ByteBuffer.allocate(16).putInt(0).putInt(tx + 1).putLong(998));
        reply(server, connect, ByteBuffer.allocate(16).putInt(0).putInt(tx).putLong(id));
        var announce = receive(server);
        assertThat(ByteBuffer.wrap(announce.getData()).getLong()).isEqualTo(id);
        int next = transaction(announce);
        reply(server, announce, ByteBuffer.allocate(20).putInt(1).putInt(next - 1).putInt(1).putLong(0));
        reply(server, announce, ByteBuffer.allocate(20).putInt(1).putInt(next).putInt(555).putLong(0));
        assertThat(result.get(2, TimeUnit.SECONDS).interval()).isEqualTo(555);
      }
    }
  }

  private static DatagramPacket accept(DatagramSocket server) throws IOException {
    var connect = receive(server);
    reply(server, connect, ByteBuffer.allocate(16).putInt(0).putInt(transaction(connect)).putLong(42));
    return receive(server);
  }

  @Test
  void ipv6UsesEighteenByteRecordsAndSkipsPortZero() throws Exception {
    var host = InetAddress.getByName("::1");
    try (var server = new DatagramSocket(0, host);
         var client = new UdpTrackerClient(URI.create("udp://[::1]:" + server.getLocalPort() + "/announce"))) {
      server.setSoTimeout(3000);
      var result = task(client);
      Thread.ofPlatform().daemon().start(result);
      var announce = accept(server);
      var response = ByteBuffer.allocate(56).putInt(1).putInt(transaction(announce)).putInt(500).putLong(0);
      response.put(host.getAddress()).putShort((short) 0).put(host.getAddress()).putShort((short) 60000);
      reply(server, announce, response);
      var peers = result.get(2, TimeUnit.SECONDS).peers();
      assertThat(peers).extracting(PeerEndpoint::address)
          .containsExactly(new java.net.InetSocketAddress(host, 60000));
    }
  }

  @Test
  void shortErrorFramesAreRejectionsWithoutEchoingRemoteText() throws Exception {
    try (var server = listener(); var client = client(server)) {
      var failed = task(client);
      Thread.ofPlatform().daemon().start(failed);
      var connect = receive(server);
      reply(server, connect, ByteBuffer.allocate(8).putInt(3).putInt(transaction(connect)));
      assertThatThrownBy(() -> failed.get(2, TimeUnit.SECONDS)).hasMessageContaining("rejected connection");
      var result = task(client);
      Thread.ofPlatform().daemon().start(result);
      var announce = accept(server);
      reply(server, announce, ByteBuffer.allocate(11).putInt(3).putInt(transaction(announce))
          .put(new byte[] {107, 101, 121}));
      assertThat(result.get(2, TimeUnit.SECONDS).failureReason()).isEqualTo("UDP tracker rejected the announce");
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {1, 1025 * 6})
  void invalidPeerListIsNeverPublished(int size) throws Exception {
    try (var server = listener(); var client = client(server)) {
      var result = task(client);
      Thread.ofPlatform().daemon().start(result);
      var announce = accept(server);
      reply(server, announce, ByteBuffer.allocate(20 + size).putInt(1).putInt(transaction(announce))
          .putInt(500).putLong(0).put(new byte[size]));
      assertThatThrownBy(() -> result.get(2, TimeUnit.SECONDS)).hasCauseInstanceOf(TrackerException.class)
          .hasMessageContaining(size == 1 ? "Incomplete" : "exceeds");
    }
  }

  @Test
  void staleRepliesCannotExtendTheRequestForever() throws Exception {
    try (var server = listener(); var client = client(server)) {
      client.setConnectTimeout(150);
      var result = task(client);
      Thread.ofPlatform().daemon().start(result);
      var connect = receive(server);
      int wrong = transaction(connect) + 1;
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
      while (!result.isDone() && System.nanoTime() < deadline) {
        reply(server, connect, ByteBuffer.allocate(16).putInt(0).putInt(wrong).putLong(0));
        java.util.concurrent.locks.LockSupport.parkNanos(10_000_000L);
      }
      assertThat(result.isDone()).isTrue();
      assertThatThrownBy(result::get).hasCauseInstanceOf(TrackerException.class).hasMessageContaining("timed out");
      assertThat(transaction(receive(server))).isEqualTo(transaction(connect));
    }
  }

  @Test
  void interruptionStopsALongWaitWithoutResending() throws Exception {
    try (var server = listener(); var client = client(server)) {
      client.setConnectTimeout(60_000);
      var result = task(client);
      Thread worker = Thread.ofPlatform().daemon().start(result);
      receive(server);
      worker.interrupt();
      assertThatThrownBy(() -> result.get(2, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
          .hasMessageContaining("cancelled");
      server.setSoTimeout(250);
      assertThatThrownBy(() -> receive(server)).isInstanceOf(SocketTimeoutException.class);
    }
  }
}
