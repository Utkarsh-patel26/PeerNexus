package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

class DialOrderTest {

    private static InetSocketAddress at(String host, int port) {
        return new InetSocketAddress(host, port);
    }

    @Test
    void theLinksCandidatesAreDialledFirstThenPeersOnTheLocalNetworkThenEverythingElse() {
        List<InetSocketAddress> discovered = List.of(at("10.0.0.9", 1), at("10.0.0.8", 2), at("203.0.113.5", 6881),
                at("10.0.0.7", 3));
        List<InetSocketAddress> local = List.of(at("192.168.1.20", 6881));
        List<InetSocketAddress> candidates = List.of(at("203.0.113.5", 6881), at("[2001:db8::1]", 6881));

        List<InetSocketAddress> order = List.copyOf(TorrentSession.dialOrder(candidates, local, discovered));

        assertThat(order).containsExactly(at("203.0.113.5", 6881), at("[2001:db8::1]", 6881),
                at("192.168.1.20", 6881), at("10.0.0.9", 1), at("10.0.0.8", 2), at("10.0.0.7", 3));
    }
}
