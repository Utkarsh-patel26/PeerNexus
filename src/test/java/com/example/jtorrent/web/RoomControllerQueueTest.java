package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.watchparty.WatchParty;
import com.example.jtorrent.watchparty.WatchPartyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The room's queue over REST: what each call asks of the party, and what is a bad request. */
class RoomControllerQueueTest {

    private WatchParty party;
    private RoomController controller;

    @BeforeEach
    void setUp() {
        AppServices services = mock(AppServices.class);
        WatchPartyService parties = mock(WatchPartyService.class);
        party = mock(WatchParty.class);
        when(services.watchParties()).thenReturn(parties);
        when(parties.party("r")).thenReturn(party);
        controller = new RoomController(services);
    }

    @Test
    void aSuggestionGoesToThePartyWithItsLocatorFileAndTitle() {
        String answer = controller.queueAdd("r", "{\"locator\":\"magnet:?xt=urn:btih:abc\",\"file\":2,\"title\":\"Film\"}");

        verify(party).queueAdd("magnet:?xt=urn:btih:abc", 2, "Film");
        assertThat(answer).contains("\"suggested\":true");
    }

    @Test
    void aSuggestionWithoutALocatorOrWithABadFileNumberIsABadRequest() {
        assertThatThrownBy(() -> controller.queueAdd("r", "{}")).isInstanceOf(HttpStatusException.class)
                .hasMessageContaining("locator");
        assertThatThrownBy(() -> controller.queueAdd("r", "{\"locator\":\"x\",\"file\":-1}"))
                .isInstanceOf(HttpStatusException.class).hasMessageContaining("file");
    }

    @Test
    void aVoteIsOnByDefaultAndOffWhenAskedAndTheNumberMustBeANumber() {
        controller.queueVote("r", "5", "");
        controller.queueVote("r", "5", "{\"on\":false}");

        verify(party).queueVote(5, true);
        verify(party).queueVote(5, false);
        assertThatThrownBy(() -> controller.queueVote("r", "five", "{}")).isInstanceOf(HttpStatusException.class);
    }

    @Test
    void removingAndPlayingNextGoToTheParty() {
        when(party.playNext()).thenReturn(true, false);

        controller.queueRemove("r", "3");
        String first = controller.queueNext("r");
        String second = controller.queueNext("r");

        verify(party).queueRemove(3);
        assertThat(first).contains("\"played\":true");
        assertThat(second).contains("\"played\":false");
    }
}
