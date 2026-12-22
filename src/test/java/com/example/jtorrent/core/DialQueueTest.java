package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.peer.PeerPriority;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
    void boundedOffersReuseCapacityAfterAWorkerTakesAPeer() throws Exception {
        DialQueue queue = new DialQueue(() -> null, () -> 6881);
        assertThat(queue.offer(peer(1), 2)).isTrue();
        assertThat(queue.offer(peer(1), 2)).isFalse();
        assertThat(queue.offer(peer(2), 2)).isTrue();
        assertThat(queue.offer(peer(3), 2)).isFalse();
        assertThat(queue.poll()).isEqualTo(peer(1));
        assertThat(queue.offer(peer(3), 2)).isTrue();
        assertThat(queue.size()).isEqualTo(2);
    }

    @Test
    void changingLocalAddressOrPortReranksWaitingPeers() throws Exception {
        InetAddress address = InetAddress.getByName("198.51.100.7");
        AtomicReference<InetAddress> mine = new AtomicReference<>(address);
        AtomicInteger port = new AtomicInteger(6881);
        DialQueue queue = new DialQueue(mine::get, port::get);
        List<InetSocketAddress> remaining = new ArrayList<>();
        for (int i = 1; i <= 50; i++) {
            InetSocketAddress candidate = new InetSocketAddress(address, 6800 + i);
            remaining.add(candidate);
            queue.add(candidate);
        }
        assertHighest(queue, remaining, mine.get(), port.get());
        port.set(7099);
        assertHighest(queue, remaining, mine.get(), port.get());
        mine.set(InetAddress.getByName("203.0.113.1"));
        assertHighest(queue, remaining, mine.get(), port.get());
        mine.set(null);
        assertThat(queue.poll()).isEqualTo(remaining.getFirst());
    }

    private static void assertHighest(DialQueue queue, List<InetSocketAddress> remaining, InetAddress mine, int port) {
        InetSocketAddress expected = remaining.stream().max(Comparator.comparingLong(
            candidate -> PeerPriority.priority(mine, port, candidate.getAddress(), candidate.getPort()))).orElseThrow();
        assertThat(queue.poll()).isEqualTo(expected);
        remaining.remove(expected);
    }

    @Test
    void newEntriesJoinTheCurrentRankingAndEqualScoresKeepArrivalOrder() throws Exception {
        InetAddress mine = InetAddress.getByName("198.51.100.7");
        DialQueue queue = new DialQueue(() -> mine, () -> 6881);
        InetSocketAddress unresolved = InetSocketAddress.createUnresolved("example.invalid", 6881);
        InetAddress remote = InetAddress.getByName("203.0.113.8");
        InetSocketAddress first = new InetSocketAddress(remote, 6882);
        InetSocketAddress second = new InetSocketAddress(remote, 6883);
        InetSocketAddress third = new InetSocketAddress(remote, 6884);
        queue.add(unresolved);
        queue.add(first);
        queue.add(second);
        assertThat(queue.poll()).isEqualTo(first);
        queue.add(third);
        assertThat(queue.poll()).isEqualTo(second);
        assertThat(queue.poll()).isEqualTo(third);
        assertThat(queue.poll()).isEqualTo(unresolved);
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
