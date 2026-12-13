package com.example.jtorrent.holepunch;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HolepunchRendezvousTest {

    private static final class FakePeer implements HolepunchRendezvous.Peer {
        final boolean supports;
        final List<HolepunchMessage> sent = new ArrayList<>();

        FakePeer(boolean supports) {
            this.supports = supports;
        }

        @Override
        public boolean supportsHolepunch() {
            return supports;
        }

        @Override
        public void send(HolepunchMessage message) {
            sent.add(message);
        }
    }

    private static InetSocketAddress at(String ip) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(ip), 6881);
    }

    @Test
    void bothSidesAreToldToConnectToEachOtherAtOnce() throws Exception {
        FakePeer a = new FakePeer(true);
        FakePeer b = new FakePeer(true);
        InetSocketAddress aAddr = at("203.0.113.1");
        InetSocketAddress bAddr = at("203.0.113.2");
        HolepunchRendezvous rendezvous = new HolepunchRendezvous(Map.of(bAddr, b)::get, bAddr::equals);

        rendezvous.handle(a, aAddr, new HolepunchMessage(HolepunchMessage.RENDEZVOUS, bAddr, 0));

        assertThat(b.sent).containsExactly(new HolepunchMessage(HolepunchMessage.CONNECT, aAddr, 0));
        assertThat(a.sent).containsExactly(new HolepunchMessage(HolepunchMessage.CONNECT, bAddr, 0));
    }

    @Test
    void everyFailureHasItsOwnErrorCode() throws Exception {
        FakePeer a = new FakePeer(true);
        FakePeer noSupport = new FakePeer(false);
        InetSocketAddress aAddr = at("203.0.113.1");
        InetSocketAddress unknown = at("203.0.113.3");
        InetSocketAddress known = at("203.0.113.4");
        InetSocketAddress plain = at("203.0.113.5");
        HolepunchRendezvous rendezvous = new HolepunchRendezvous(Map.of(plain, noSupport)::get, known::equals);

        rendezvous.handle(a, aAddr, new HolepunchMessage(HolepunchMessage.RENDEZVOUS, unknown, 0));
        rendezvous.handle(a, aAddr, new HolepunchMessage(HolepunchMessage.RENDEZVOUS, known, 0));
        rendezvous.handle(a, aAddr, new HolepunchMessage(HolepunchMessage.RENDEZVOUS, plain, 0));
        rendezvous.handle(a, aAddr, new HolepunchMessage(HolepunchMessage.RENDEZVOUS, aAddr, 0));

        assertThat(a.sent).extracting(HolepunchMessage::errorCode).containsExactly(HolepunchMessage.ERR_NO_SUCH_PEER,
                HolepunchMessage.ERR_NOT_CONNECTED, HolepunchMessage.ERR_NO_SUPPORT, HolepunchMessage.ERR_NO_SELF);
        assertThat(a.sent).extracting(HolepunchMessage::type).containsOnly(HolepunchMessage.ERROR);
        assertThat(noSupport.sent).isEmpty();
    }
}
