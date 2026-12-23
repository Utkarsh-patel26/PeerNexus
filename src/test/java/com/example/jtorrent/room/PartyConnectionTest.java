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

  private static RoomOptions quick() {
    return RoomHarness.options().handover(5_000, 1_500);
  }

  private record Party(PartyConnection connection, Room room) implements AutoCloseable {
    @Override
    public void close() {
      room.leave();
      connection.close();
    }
  }

  private com.example.jtorrent.identity.NodeIdentity identity(String name) throws IOException {
    return new IdentityStore(dir.resolve(name)).loadOrCreate();
  }

  private Party host(String name) throws IOException {
    var me = identity(name);
    PartyConnection connection = new PartyConnection(me);
    var address = connection.host(InetAddress.getByName("127.0.0.1"));
    return new Party(connection, Room.create(me, name, "Movie", List.of(address), connection, quick()));
  }

  private Party guest(String name, Room of) throws IOException {
    var me = identity(name);
    PartyConnection connection = new PartyConnection(me);
    connection.connect(of.link().relays());
    return new Party(connection, Room.join(of.link(), me, name, connection, quick()));
  }

  private static void until(java.util.concurrent.Callable<Boolean> test) {
    org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).until(test);
  }

  @Test
  void aGuestComesBackWhenItsConnectionBreaks() throws Exception {
    try (Party ada = host("Ada"); Party ben = guest("Ben", ada.room)) {
      ben.connection.dropForTest();
      until(() -> ada.room.members().stream().filter(RoomMember::present).count() == 2 && ben.room.isConnected());
      assertThat(ben.room.isClosed()).isFalse();
      assertThat(ben.room.isHost()).isFalse();
    }
  }

  @Test
  void whenTheHostLeavesThePartyEndsForEveryone() throws Exception {
    Party ada = host("Ada");
    try (Party ben = guest("Ben", ada.room)) {
      var events = new RoomHarness.Events();
      ben.room.addListener(events);
      ada.close();
      events.await(RoomEvent.Closed.class, closed -> closed.reason().contains("ended the party"));
      assertThat(ben.room.isHost()).isFalse();
    }
  }

  @Test
  void whenTheHostsComputerVanishesThePartyEndsAfterAWhileInsteadOfWaitingForever() throws Exception {
    Party ada = host("Ada");
    try (Party ben = guest("Ben", ada.room)) {
      var events = new RoomHarness.Events();
      ben.room.addListener(events);
      ada.connection.close();
      events.await(RoomEvent.Reconnecting.class, event -> true);
      events.await(RoomEvent.Closed.class, closed -> closed.reason().contains("can no longer be reached"));
      assertThat(ben.room.isHost()).as("nobody promotes itself where nobody can reach it").isFalse();
    }
    ada.close();
  }

  @Test
  void aPartyOnThisNetworkMovesToTheComputerOfTheNextHost() throws Exception {
    try (Party ada = host("Ada"); Party ben = guest("Ben", ada.room); Party cleo = guest("Cleo", ada.room)) {
      var before = ada.room.link().relays();
      var atBen = new RoomHarness.Events();
      ben.room.addListener(atBen);
      until(() -> ben.room.members().size() == 3);
      ada.room.offerHost(ben.room.myNodeId());
      atBen.await(RoomEvent.HostOffer.class, offer -> offer.state().equals("offered"));
      ben.room.answerOffer(true);

      for (Party party : List.of(ada, ben, cleo)) {
        until(() -> party.room.isConnected() && party.room.members().stream().filter(RoomMember::present).count() == 3);
        assertThat(party.room.link().relays()).isEqualTo(ben.room.link().relays()).isNotEqualTo(before);
      }
      assertThat(ben.room.isHost()).isTrue();
      assertThat(ada.room.isHost()).isFalse();
      assertThat(ben.connection.local()).isTrue();
      assertThat(ada.connection.local()).isFalse();
      until(() -> {
        try (Socket old = new Socket("127.0.0.1", before.get(0).getPort())) {
          return false;
        } catch (IOException e) {
          return true; // the first host's listener is closed
        }
      });
      try (Party dora = guest("Dora", ada.room)) {
        assertThat(dora.room.members()).hasSize(4);
      }
    }
  }

  @Test
  void whenTheHostsComputerGetsAnotherAddressThePartyOpensThereAndANewInviteWorks() throws Exception {
    var gone = new java.util.concurrent.atomic.AtomicBoolean();
    InetAddress loopback = InetAddress.getByName("127.0.0.1");
    var me = identity("Ada");
    PartyConnection connection = new PartyConnection(me, new PartyConnection.Addresses() {
      @Override
      public InetAddress current() {
        return loopback;
      }

      @Override
      public boolean has(InetAddress address) {
        return !gone.get();
      }
    });
    var first = connection.host(loopback);
    Room room = Room.create(me, "Ada", "Movie", List.of(first), connection, quick());
    connection.onMoved(room::movedTo);
    try (Party ada = new Party(connection, room)) {
      var events = new RoomHarness.Events();
      room.addListener(events);
      connection.dropForTest();
      until(connection::isReady);
      assertThat(room.link().relays()).as("a short interruption changes nothing").containsExactly(first);

      gone.set(true);
      connection.dropForTest();
      events.await(RoomEvent.Notice.class, notice -> notice.text().contains("send the new one"));
      gone.set(false);
      until(connection::isReady);

      assertThat(room.link().relays()).hasSize(1).doesNotContain(first);
      assertThatThrownBy(() -> new Socket(loopback, first.getPort()).close()).isInstanceOf(IOException.class);
      try (Party ben = guest("Ben", room)) {
        assertThat(ben.room().members()).hasSize(2);
        assertThat(ada.room().isHost()).isTrue();
      }
    }
  }

  @Test
  void theWayToHostIsNeverChangedSilently() throws Exception {
    var me = identity("Ada");
    try (var rooms = new RoomService(me, new RelayRoomTransport(() -> null, me),
        () -> List.of(java.net.URI.create("https://relay.invalid")), RoomOptions.defaults(), null)) {
      rooms.waitForRelay(0);
      for (String mode : new String[] {null, "internet"}) {
        assertThatThrownBy(() -> rooms.createParty(null, null, null, mode)).hasMessageContaining("not connected");
      }
      assertThatThrownBy(() -> rooms.createParty(null, null, "wss://relay.invalid/relay", "local"))
          .hasMessageContaining("does not use a relay");
      for (String wrong : new String[] {"not an address", "ftp://relay.invalid", "wss://"}) {
        assertThatThrownBy(() -> rooms.createParty(null, null, wrong, "internet")).as(wrong)
            .isInstanceOf(RoomException.class);
      }
      assertThat(rooms.rooms()).isEmpty();
      assertThat(rooms.hosting()).containsEntry("relay", "relay.invalid").containsEntry("relayConnected", false);
    }
    try (var rooms = new RoomService(me, new RelayRoomTransport(() -> null, me), List::of, RoomOptions.defaults(), null)) {
      assertThatThrownBy(() -> rooms.createParty(null, null, null, "internet")).hasMessageContaining("needs a relay");
    }
  }

  @Test
  void aCodeOpensTheInvitationAndEndsWithIt() throws Exception {
    try (Party ada = host("Ada")) {
      RoomCode code = RoomCode.publish(ada.room.link());
      assertThat(code.text()).matches("[A-Z2-7]{4}-[A-Z2-7]{4}-[A-Z2-7]{4}@127\\.0\\.0\\.1:\\d+");
      assertThat(RoomCode.looksLike(code.text())).isTrue();
      assertThat(RoomCode.looksLike(ada.room.link().peerNexus())).isFalse();
      assertThat(RoomCode.redeem(code.text().toLowerCase(java.util.Locale.ROOT), null).peerNexus())
          .isEqualTo(ada.room.link().peerNexus());
      String letters = code.text().substring(0, 14);
      assertThat(RoomCode.redeem(letters, ada.room.link().relays().get(0)).peerNexus())
          .isEqualTo(ada.room.link().peerNexus());
      assertThatThrownBy(() -> RoomCode.redeem(letters, null)).hasMessageContaining("Add the relay");

      ada.room.setLocked(true);
      try (var viewer = new RoomService(identity("Ben"), new RelayRoomTransport(() -> null, identity("Ben")),
          List::of, quick(), null)) {
        assertThatThrownBy(() -> viewer.joinParty(code.text(), "Ben")).hasMessageContaining("locked");
        ada.room.setLocked(false);
        assertThat(viewer.joinParty(code.text(), "Ben").members()).hasSize(2);
      }
      code.end();
      assertThatThrownBy(() -> RoomCode.redeem(code.text(), null)).hasMessageContaining("does not work");
    }
  }
}
