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
            int fresh;
            try (ServerSocket probe = new ServerSocket(0)) {
                fresh = probe.getLocalPort();
            }
            Deque<Integer> offered = new ArrayDeque<>(java.util.List.of(busy, fresh));
            int port = FreePorts.next(offered::pop);
            assertThat(port).isEqualTo(fresh).isNotEqualTo(busy);
        }
    }

    @Test
    void aPortIsNeverHandedOutTwice() throws Exception {
        int first = FreePorts.next();
        int fresh;
        try (ServerSocket probe = new ServerSocket(0)) {
            fresh = probe.getLocalPort();
        }
        Deque<Integer> offered = new ArrayDeque<>(java.util.List.of(first, fresh));
        int second = FreePorts.next(offered::pop);
        assertThat(second).isEqualTo(fresh).isNotEqualTo(first);
    }
}
