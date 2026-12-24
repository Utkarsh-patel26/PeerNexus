package com.example.jtorrent.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.net.SocketException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class FreePortsTest {

    @Test
    void aPortThatIsTakenForUdpIsNotHandedOutEvenWhenItsTcpSideIsFree() throws Exception {
        try (DatagramSocket udpHolder = reserveUdpOnly()) {
            int busy = udpHolder.getLocalPort();
            assertThat(FreePorts.freeForBoth(busy)).isFalse();
            AtomicInteger offers = new AtomicInteger();
            int port = FreePorts.next(() -> offers.getAndIncrement() == 0 ? busy : FreePorts.belowTheSystemsOwn());
            assertThat(port).isNotEqualTo(busy);
            assertThat(offers.get()).as("the busy one was offered first and refused").isGreaterThanOrEqualTo(2);
        }
    }

    @Test
    void aPortIsNeverHandedOutTwice() throws Exception {
        int first = FreePorts.next();
        AtomicInteger offers = new AtomicInteger();
        int second = FreePorts.next(() -> offers.getAndIncrement() == 0 ? first : FreePorts.belowTheSystemsOwn());
        assertThat(second).isNotEqualTo(first);
        assertThat(offers.get()).as("the first one was offered first and refused").isGreaterThanOrEqualTo(2);
    }

    @Test
    void aPortIsNotOneTheSystemCouldGiveToAnotherSocketMeanwhile() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(FreePorts.next()).isBetween(FreePorts.FIRST, FreePorts.LAST - 1).isLessThan(32_768);
        }
    }

    private static DatagramSocket reserveUdpOnly() throws Exception {
        // Reserve UDP first. An OS can offer an entire run of TCP ports that are busy for UDP.
        for (int attempt = 0; attempt < 100; attempt++) {
            DatagramSocket udp = new DatagramSocket(0);
            try (ServerSocket tcp = new ServerSocket(udp.getLocalPort())) {
                assertThat(tcp.getLocalPort()).isEqualTo(udp.getLocalPort());
                return udp;
            } catch (java.io.IOException busy) {
                udp.close();
            }
        }
        throw new SocketException("Could not reserve a UDP-only fixture port");
    }
}
