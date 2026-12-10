package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.core.PeerControl;
import com.example.jtorrent.gui.presenter.PeerActionsPresenter.Outcome;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The peer table's Disconnect and Ban menu actions, without JavaFX. */
class PeerActionsPresenterTest {

    private final List<InetSocketAddress> disconnected = new ArrayList<>();
    private final List<String> banned = new ArrayList<>();
    private boolean knownPeer = true;
    private int closedByBan = 1;

    private final PeerControl control = new PeerControl() {
        @Override
        public boolean disconnectPeer(InetSocketAddress address) {
            disconnected.add(address);
            return knownPeer;
        }

        @Override
        public int banPeer(String ip) {
            banned.add(ip);
            return closedByBan;
        }
    };

    private final PeerActionsPresenter presenter = new PeerActionsPresenter(control);

    @Test
    void disconnectParsesTheTableAddressAndCallsTheSession() {
        Outcome outcome = presenter.disconnect("203.0.113.9:6881");

        assertThat(outcome.ok()).isTrue();
        assertThat(outcome.message()).isEqualTo("Disconnected 203.0.113.9:6881");
        assertThat(disconnected).containsExactly(new InetSocketAddress("203.0.113.9", 6881));
    }

    @Test
    void disconnectOfAPeerThatIsAlreadyGoneSaysSo() {
        knownPeer = false;

        Outcome outcome = presenter.disconnect("203.0.113.9:6881");

        assertThat(outcome.ok()).isFalse();
        assertThat(outcome.message()).isEqualTo("203.0.113.9:6881 is no longer connected");
    }

    @Test
    void banUsesTheHostOnlyNotThePort() {
        Outcome outcome = presenter.ban("203.0.113.9:6881");

        assertThat(banned).containsExactly("203.0.113.9");
        assertThat(outcome.ok()).isTrue();
        assertThat(outcome.message()).isEqualTo("Banned 203.0.113.9 (1 connection closed)");
    }

    @Test
    void ipv6AddressesInBracketsAreHandled() {
        presenter.ban("[2001:db8::5]:51413");
        presenter.disconnect("[2001:db8::5]:51413");

        assertThat(banned).containsExactly("2001:db8:0:0:0:0:0:5");
        assertThat(disconnected.get(0).getPort()).isEqualTo(51413);
        assertThat(disconnected.get(0).getAddress().getHostAddress()).isEqualTo("2001:db8:0:0:0:0:0:5");
    }

    @Test
    void textThatIsNotAnAddressDoesNothing() {
        for (String bad : new String[] {"", "garbage", "1.2.3.4", "1.2.3.4:notaport", "host.example:80", null}) {
            Outcome disconnect = presenter.disconnect(bad);
            Outcome ban = presenter.ban(bad);

            assertThat(disconnect.ok()).as("disconnect %s", bad).isFalse();
            assertThat(ban.ok()).as("ban %s", bad).isFalse();
            assertThat(ban.message()).startsWith("Not a peer address");
        }
        assertThat(disconnected).isEmpty();
        assertThat(banned).isEmpty();
    }

    @Test
    void theBanMessageIsPluralWhenSeveralConnectionsWereClosed() {
        closedByBan = 3;

        assertThat(presenter.ban("203.0.113.9:1").message()).isEqualTo("Banned 203.0.113.9 (3 connections closed)");
    }
}
