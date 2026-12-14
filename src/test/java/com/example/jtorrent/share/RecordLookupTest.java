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
    void withTheDhtOnThereIsANodeOnItsOwnPortAndABadBootstrapEntryDoesNotStopIt() {
        Config config = new Config();
        config.setDhtEnabled(true);
        config.setDhtBootstrapNodes(List.of("not-a-host-port", "127.0.0.1:notaport", "127.0.0.1:9"));

        DhtNode node = RecordLookup.open(config);

        assertThat(node).isNotNull();
        assertThat(node.getPort()).isPositive();
        node.close();
    }
}
