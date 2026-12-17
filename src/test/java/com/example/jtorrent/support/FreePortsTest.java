package com.example.jtorrent.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.util.ArrayDeque;
import java.util.Deque;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class FreePortsTest {

    @Test
    void aPortThatIsTakenForUdpIsNotHandedOutEvenWhenItsTcpSideIsFree() throws Exception {
        try (DatagramSocket udpHolder = new DatagramSocket(0)) {
            int busy = udpHolder.getLocalPort();
            Deque<Integer> offered = new ArrayDeque<>();
            offered.add(busy);
            offered.addAll(freshPorts(20)); // some of these may have been handed out before in this run: there are many
            int port = FreePorts.next(offered::pop);
            assertThat(port).isNotEqualTo(busy);
            assertThat(offered).as("the busy one was offered first and refused").hasSizeLessThan(21);
        }
    }

    @Test
    void aPortIsNeverHandedOutTwice() throws Exception {
        int first = FreePorts.next();
        Deque<Integer> offered = new ArrayDeque<>();
        offered.add(first);
        offered.addAll(freshPorts(20));
        int second = FreePorts.next(offered::pop);
        assertThat(second).isNotEqualTo(first);
        assertThat(offered).as("the first one was offered first and refused").hasSizeLessThan(21);
    }

    /** Several different ports that are free right now (all held open at once, so they cannot repeat). */
    private static java.util.List<Integer> freshPorts(int count) throws Exception {
        java.util.List<ServerSocket> held = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < count; i++) {
                held.add(new ServerSocket(0));
            }
            return held.stream().map(ServerSocket::getLocalPort).toList();
        } finally {
            for (ServerSocket socket : held) {
                socket.close();
            }
        }
    }
}
