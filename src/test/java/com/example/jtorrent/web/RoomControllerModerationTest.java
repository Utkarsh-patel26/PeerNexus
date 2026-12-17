package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.room.RoomException;
import com.example.jtorrent.room.RoomService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The host's moderation over REST: what each action asks of the room, and what is refused. */
class RoomControllerModerationTest {

    private RoomService rooms;
    private RoomController controller;

    @BeforeEach
    void setUp() {
        AppServices services = mock(AppServices.class);
        rooms = mock(RoomService.class);
        org.mockito.Mockito.when(services.rooms()).thenReturn(rooms);
        controller = new RoomController(services);
    }

    @Test
    void eachActionAsksTheRoomForExactlyThat() {
        controller.moderate("r", "{\"action\":\"mute\",\"nodeId\":\"AAA\"}");
        controller.moderate("r", "{\"action\":\"remove\",\"nodeId\":\"BBB\"}");
        controller.moderate("r", "{\"action\":\"lock\"}");
        controller.moderate("r", "{\"action\":\"unlock\"}");

        verify(rooms).askToMute("r", "AAA");
        verify(rooms).remove("r", "BBB");
        verify(rooms).setLocked("r", true);
        verify(rooms).setLocked("r", false);
    }

    @Test
    void allowingAndTakingBackTheControlsGoToThePartyWithTheDecodedNode() {
        com.example.jtorrent.watchparty.WatchPartyService parties = mock(com.example.jtorrent.watchparty.WatchPartyService.class);
        com.example.jtorrent.watchparty.WatchParty party = mock(com.example.jtorrent.watchparty.WatchParty.class);
        AppServices services = mock(AppServices.class);
        org.mockito.Mockito.when(services.rooms()).thenReturn(rooms);
        org.mockito.Mockito.when(services.watchParties()).thenReturn(parties);
        org.mockito.Mockito.when(parties.party("r")).thenReturn(party);
        RoomController own = new RoomController(services);
        byte[] node = new byte[32];
        node[0] = 7;
        String text = com.example.jtorrent.util.Base32.encode(node);

        own.moderate("r", "{\"action\":\"allow-control\",\"nodeId\":\"" + text + "\"}");
        own.moderate("r", "{\"action\":\"revoke-control\",\"nodeId\":\"" + text + "\"}");

        verify(party).allowControl(node, true);
        verify(party).allowControl(node, false);
        assertThatThrownBy(() -> own.moderate("r", "{\"action\":\"allow-control\"}"))
                .isInstanceOf(HttpStatusException.class).hasMessageContaining("nodeId");
    }

    @Test
    void aMissingOrUnknownActionOrNodeIsABadRequest() {
        assertThatThrownBy(() -> controller.moderate("r", "{}")).isInstanceOf(HttpStatusException.class)
                .extracting(e -> ((HttpStatusException) e).status()).isEqualTo(400);
        assertThatThrownBy(() -> controller.moderate("r", "{\"action\":\"ban\"}")).isInstanceOf(HttpStatusException.class)
                .hasMessageContaining("must be");
        assertThatThrownBy(() -> controller.moderate("r", "{\"action\":\"mute\"}")).isInstanceOf(HttpStatusException.class)
                .hasMessageContaining("nodeId");
    }

    @Test
    void whatTheRoomRefusesIsAConflictWithItsMessage() {
        doThrow(new RoomException("Only the host can remove someone")).when(rooms).remove("r", "CCC");

        assertThatThrownBy(() -> controller.moderate("r", "{\"action\":\"remove\",\"nodeId\":\"CCC\"}"))
                .isInstanceOf(HttpStatusException.class).hasMessageContaining("Only the host")
                .extracting(e -> ((HttpStatusException) e).status()).isEqualTo(409);
        assertThat(controller.moderate("r", "{\"action\":\"lock\"}")).contains("lock");
    }
}
