package com.example.jtorrent.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The connect timeout of a UDP tracker client governs the connect exchange, the read timeout the others. */
class UdpTrackerTimeoutsTest {

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aTrackerThatNeverAnswersTheConnectRequestIsGivenUpOnAfterTheConnectTimeoutNotTheReadTimeout()
            throws Exception {
        try (DatagramSocket silent = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            UdpTrackerClient client = new UdpTrackerClient(
                    URI.create("udp://127.0.0.1:" + silent.getLocalPort() + "/announce"));
            client.setConnectTimeout(100);
            client.setReadTimeout(600_000);
            AnnounceRequest request = new AnnounceRequest(new byte[20], new byte[20], 6881, 0, 0, 1024,
                    AnnounceRequest.Event.STARTED);

            long start = System.nanoTime();
            assertThatThrownBy(() -> client.announce(request)).isInstanceOf(TrackerException.class)
                    .hasMessageContaining("timed out");

            assertThat((System.nanoTime() - start) / 1_000_000).as("milliseconds spent").isLessThan(10_000);
        }
    }
}
