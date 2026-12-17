package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.peer.PeerPriority;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

class DialQueueTest {

    private static InetSocketAddress peer(int n) throws Exception {
        return new InetSocketAddress(InetAddress.getByName("203.0." + (n % 250) + "." + (n / 250 + 1)), 6881 + n % 7);
    }

    @Test
    void withoutAnAddressOfItsOwnThePeerThatWaitedLongestComesFirst() throws Exception {
        DialQueue queue = new DialQueue(() -> null, () -> 6881);
        for (int i = 0; i < 5; i++) {
            queue.add(peer(i));
        }
        for (int i = 0; i < 5; i++) {
            assertThat(queue.poll()).isEqualTo(peer(i));
        }
        assertThat(queue.poll()).isNull();
    }

    @Test
    void withItTheHighestCanonicalPriorityComesFirstAndSoOnDown() throws Exception {
        InetAddress me = InetAddress.getByName("198.51.100.7");
        DialQueue queue = new DialQueue(() -> me, () -> 6881);
        List<InetSocketAddress> peers = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            peers.add(peer(i));
            queue.add(peer(i));
        }
        peers.sort(Comparator.comparingLong((InetSocketAddress p) -> PeerPriority.priority(me, 6881, p.getAddress(), p.getPort())).reversed());
        for (InetSocketAddress expected : peers) {
            assertThat(queue.poll()).isEqualTo(expected);
        }
    }

    @Test
    void aPeerIsQueuedOnce() throws Exception {
        DialQueue queue = new DialQueue(() -> null, () -> 6881);
        assertThat(queue.add(peer(1))).isTrue();
        assertThat(queue.add(peer(1))).isFalse();
        assertThat(queue.size()).isEqualTo(1);
        assertThat(queue.contains(peer(1))).isTrue();
    }

    @Test
    void anAddressCountsOnlyWhenThreePeersAgreeAndItIsTheOneMostSaid() throws Exception {
        ExternalAddress external = new ExternalAddress();
        byte[] liar = {1, 2, 3, 4};
        byte[] truth = {(byte) 198, 51, 100, 7};
        external.vote(liar);
        assertThat(external.get()).isNull();
        external.vote(truth);
        external.vote(truth);
        assertThat(external.get()).isNull();
        external.vote(truth);
        assertThat(external.get()).isEqualTo(InetAddress.getByAddress(truth));
        for (int i = 0; i < 2; i++) {
            external.vote(liar);
        }
        assertThat(external.get()).isEqualTo(InetAddress.getByAddress(truth));
    }

    @Test
    void loopbackAndNonsenseAreNotVotes() {
        ExternalAddress external = new ExternalAddress();
        for (int i = 0; i < 5; i++) {
            external.vote(new byte[] {127, 0, 0, 1});
            external.vote(new byte[] {1, 2, 3});
            external.vote("text");
            external.vote(null);
        }
        assertThat(external.get()).isNull();
    }
}
