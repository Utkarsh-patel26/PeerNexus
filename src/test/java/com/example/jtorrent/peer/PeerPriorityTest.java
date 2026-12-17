package com.example.jtorrent.peer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;

class PeerPriorityTest {

    private static InetAddress ip(String text) throws Exception {
        return InetAddress.getByName(text);
    }

    @Test
    void theFirstExampleOfTheSpecificationGivesItsNumber() throws Exception {
        assertThat(PeerPriority.priority(ip("123.213.32.10"), 6881, ip("98.76.54.32"), 6881)).isEqualTo(0xec2d7224L);
    }

    @Test
    void theSecondExampleOfTheSpecificationGivesItsNumber() throws Exception {
        assertThat(PeerPriority.priority(ip("123.213.32.10"), 6881, ip("123.213.32.234"), 6881)).isEqualTo(0x99568189L);
    }

    @Test
    void bothEndsComputeTheSameNumber() throws Exception {
        assertThat(PeerPriority.priority(ip("98.76.54.32"), 1, ip("123.213.32.10"), 2))
                .isEqualTo(PeerPriority.priority(ip("123.213.32.10"), 2, ip("98.76.54.32"), 1));
        assertThat(PeerPriority.priority(ip("2001:db8:1:2::5"), 1, ip("2001:db8:77:9::8"), 2))
                .isEqualTo(PeerPriority.priority(ip("2001:db8:77:9::8"), 2, ip("2001:db8:1:2::5"), 1));
    }

    @Test
    void anAddressInTheSameSlash24IsToldApartByTheLastByte() throws Exception {
        long one = PeerPriority.priority(ip("10.1.2.3"), 1, ip("10.1.2.4"), 1);
        long other = PeerPriority.priority(ip("10.1.2.3"), 1, ip("10.1.2.5"), 1);
        assertThat(one).isNotEqualTo(other);
    }

    @Test
    void farAwayAddressesThatDifferOnlyInTheMaskedBitsGiveTheSameNumber() throws Exception {
        // different /16 from here: only the first two bytes and the 0x55 bits of the other two count
        long one = PeerPriority.priority(ip("1.2.3.4"), 1, ip("9.9.0.0"), 1);
        long same = PeerPriority.priority(ip("1.2.3.4"), 1, ip("9.9.170.170"), 1); // 170 = 0xAA: no 0x55 bit set
        assertThat(one).isEqualTo(same);
    }

    @Test
    void theSameAddressIsToldApartByThePorts() throws Exception {
        long a = PeerPriority.priority(ip("10.0.0.1"), 6881, ip("10.0.0.1"), 6882);
        long b = PeerPriority.priority(ip("10.0.0.1"), 6881, ip("10.0.0.1"), 6883);
        assertThat(a).isNotEqualTo(b);
        assertThat(PeerPriority.priority(ip("10.0.0.1"), 6882, ip("10.0.0.1"), 6881)).isEqualTo(a);
    }
}
