package com.example.jtorrent.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.identity.IdentityStore;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class PartyConnectionTest {
  @TempDir
  Path dir;

  @Test
  void inviteNeedsNoConfiguredRelayAndListenerCloses() throws Exception {
    var host = new IdentityStore(dir.resolve("host")).loadOrCreate();
    var guest = new IdentityStore(dir.resolve("guest")).loadOrCreate();
    InetAddress loopback = InetAddress.getByName("127.0.0.1");
    int port;
    try (var connection = new PartyConnection(host);
         var viewer = new RoomService(guest, new RelayRoomTransport(() -> null, guest),
             List::of, RoomOptions.defaults(), null)) {
      var address = connection.host(loopback);
      port = address.getPort();
      Room party = Room.create(host, "Ada", "Movie", List.of(address), connection.transport, RoomOptions.defaults());
      Room joined = viewer.joinParty(party.link().peerNexus(), "Ben");
      assertThat(joined.id()).isEqualTo(party.id());
      assertThat(joined.members()).hasSize(2);
      viewer.leave(joined.id());
      party.leave();
    }
    // on Linux the port is released only once the thread blocked in accept has woken
    org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(
        () -> assertThatThrownBy(() -> new Socket(loopback, port).close()).isInstanceOf(IOException.class));
  }

  @Test
  void invalidInternetOverrideDoesNotOpenARoom() throws Exception {
    var host = new IdentityStore(dir).loadOrCreate();
    try (var rooms = new RoomService(host, new RelayRoomTransport(() -> null, host),
        List::of, RoomOptions.defaults(), null)) {
      assertThatThrownBy(() -> rooms.createParty(null, null, "ws://example.test"))
          .isInstanceOf(RoomException.class);
      assertThat(rooms.rooms()).isEmpty();
    }
  }
}
