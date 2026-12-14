package com.example.jtorrent.utp;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.DhtSettings;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** BEP 29: uTP and the DHT on one UDP socket, told apart by the first byte of each datagram. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class UtpDhtSharedPortTest {

    @Test
    void theDhtAnswersOnThePortThatCarriesUtpStreams() throws Exception {
        try (UdpPort shared = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                UdpPort dialer = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                DhtNode node = new DhtNode(DhtSettings.loopback().sharing(shared));
                DhtNode asker = new DhtNode(DhtSettings.loopback())) {
            assertThat(node.sharesPortWithUtp()).isTrue();
            assertThat(node.getPort()).isEqualTo(shared.localPort());
            BlockingQueue<UtpSocket> accepted = new LinkedBlockingQueue<>();
            shared.utp().onAccept(accepted::add);

            UtpSocket client = dialer.utp().newSocket();
            client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), shared.localPort()), 5_000);
            UtpSocket server = accepted.poll(5, TimeUnit.SECONDS);
            assertThat(server).isNotNull();
            client.getOutputStream().write("over utp".getBytes(StandardCharsets.US_ASCII));
            client.getOutputStream().flush();
            server.setSoTimeout(5_000);

            boolean answered = asker.ping(new InetSocketAddress(InetAddress.getLoopbackAddress(), shared.localPort()));

            assertThat(answered).as("a DHT ping to the shared port").isTrue();
            assertThat(new String(server.getInputStream().readNBytes(8), StandardCharsets.US_ASCII))
                    .isEqualTo("over utp");
            assertThat(asker.getWorkingNodes()).isNotEmpty();
        }
    }

    @Test
    void aSecondNodeOnTheSamePortOpensItsOwnSocketInstead() throws Exception {
        try (UdpPort shared = UdpPort.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                DhtNode first = new DhtNode(DhtSettings.loopback().sharing(shared));
                DhtNode second = new DhtNode(DhtSettings.loopback().sharing(shared))) {
            assertThat(first.sharesPortWithUtp()).isTrue();
            assertThat(second.sharesPortWithUtp()).isFalse();
            assertThat(second.getPort()).isNotEqualTo(shared.localPort());
        }
    }
}
