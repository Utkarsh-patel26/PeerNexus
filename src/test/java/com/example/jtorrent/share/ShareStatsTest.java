package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShareStatsTest {

    private static BitSet pieces(int... held) {
        BitSet set = new BitSet();
        for (int piece : held) {
            set.set(piece);
        }
        return set;
    }

    @Test
    void progressIgnoresPaddingWithoutChangingThePeerSnapshot() {
        BitSet held = pieces(0, 2, 3, 7);
        assertThat(ShareStats.percent(held, 3)).isEqualTo(66);
        assertThat(held).isEqualTo(pieces(0, 2, 3, 7));
        assertThat(ShareStats.percent(held, 1)).isEqualTo(100);
        assertThat(ShareStats.percent(null, 3)).isZero();
        assertThat(ShareStats.percent(held, 0)).isZero();
    }

    @Test
    void recipientAddressesDistinguishIpv6PortsAndAllowUnresolvedHosts() {
        var ipv6 = new java.net.InetSocketAddress("::1", 5555);
        assertThat(ShareInfo.endpoint(ipv6)).isEqualTo("[" + ipv6.getAddress().getHostAddress() + "]:5555");
        assertThat(ShareInfo.endpoint(new java.net.InetSocketAddress("127.0.0.1", 8))).isEqualTo("127.0.0.1:8");
        assertThat(ShareInfo.endpoint(java.net.InetSocketAddress.createUnresolved("peer.test", 9)))
                .isEqualTo("peer.test:9");
    }

    @Test
    void availabilityStopsAtTheFirstMissingPiece() {
        BitSet sparse = new BitSet() {
            @Override
            public boolean get(int index) {
                assertThat(index).isZero();
                return false;
            }
        };
        assertThat(ShareStats.availability(List.of(sparse), 1000000)).isZero();
    }

    @Test
    void aPeerHoldingEveryPieceIsACopyAndOnlyThen() {
        List<BitSet> peers = List.of(pieces(0, 1, 2), pieces(0, 2), pieces(0, 1, 2));

        assertThat(ShareStats.copies(peers, 3)).isEqualTo(2);
        assertThat(ShareStats.safeToGoOffline(peers, 3)).isTrue();
    }

    @Test
    void peersThatHoldPartsBetweenThemAreNotACopyAndMeanTheSenderMustStay() {
        List<BitSet> peers = List.of(pieces(0, 1), pieces(2));

        assertThat(ShareStats.copies(peers, 3)).isZero();
        assertThat(ShareStats.safeToGoOffline(peers, 3)).isFalse();
        assertThat(ShareStats.availability(peers, 3)).as("every piece is somewhere").isEqualTo(1);
    }

    @Test
    void availabilityIsTheRarestPieceAndZeroWhenOneExistsOnlyAtTheSender() {
        List<BitSet> peers = List.of(pieces(0, 1), pieces(0, 1), pieces(0));

        assertThat(ShareStats.availability(peers, 3)).isZero();
        assertThat(ShareStats.availability(List.of(pieces(0, 1, 2), pieces(0, 1, 2), pieces(1, 2, 0)), 3))
                .isEqualTo(3);
    }

    @Test
    void peersThatHaveNotSaidWhatTheyHoldAndEmptyListsCountForNothing() {
        List<BitSet> peers = new ArrayList<>();
        peers.add(null);

        assertThat(ShareStats.copies(peers, 3)).isZero();
        assertThat(ShareStats.availability(peers, 3)).isZero();
        assertThat(ShareStats.availability(List.of(), 0)).isZero();
        assertThat(ShareStats.copies(List.of(new BitSet()), 0)).as("no pieces, no copy").isZero();
    }
}
