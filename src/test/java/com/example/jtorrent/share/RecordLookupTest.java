package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.dht.DhtNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class RecordLookupTest {

    @Test
    void withTheDhtSwitchedOffThereIsNoNode() {
        Config config = new Config();
        config.setDhtEnabled(false);

        assertThat(RecordLookup.open(config)).isNull();
    }

    @Test
    void malformedPortCannotPreventJoiningTheOtherConfiguredRouter() throws Exception {
        try (var router = new DhtNode(com.example.jtorrent.dht.DhtSettings.loopback())) {
            Config config = new Config();
            config.setDhtEnabled(true);
            config.setDhtBootstrapNodes(List.of("127.0.0.1:90000", "127.0.0.1:" + router.getPort()));
            try (var node = RecordLookup.open(config)) {
                assertThat(node.awaitFirstContact(5000)).isTrue();
                assertThat(node.getWorkingNodes()).contains(new java.net.InetSocketAddress("127.0.0.1", router.getPort()));
            }
        }
    }

    @Test
    void withTheDhtOnThereIsANodeOnItsOwnPortAndABadBootstrapEntryDoesNotStopIt() throws Exception {
        Config config = new Config();
        config.setDhtEnabled(true);
        try (var silent = new java.net.DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1"))) {
            config.setDhtBootstrapNodes(List.of("not-a-host-port", "127.0.0.1:notaport",
                    "127.0.0.1:" + silent.getLocalPort()));
            try (DhtNode node = RecordLookup.open(config)) {
                assertThat(node).isNotNull();
                assertThat(node.getPort()).isPositive();
            }
        }
    }
}
