package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class PeerStoreTest {

    private final AtomicLong now = new AtomicLong();
    private final PeerStore store = new PeerStore(now::get);

    @Test
    void aRepeatedAnnouncementExtendsTheLifetimeWithoutAddingADuplicate() {
        byte[] hash = hash(1);
        store.announce(hash, peer(1));
        store.announce(hash, peer(2));
        now.addAndGet(PeerStore.PEER_TTL_MILLIS / 2);
        store.announce(hash, peer(1));
        assertThat(store.peers(hash)).containsExactly(peer(2), peer(1));
        now.set(PeerStore.PEER_TTL_MILLIS);
        assertThat(store.peers(hash)).containsExactly(peer(1));
        now.addAndGet(PeerStore.PEER_TTL_MILLIS);
        assertThat(store.count()).isZero();
        assertThat(store.peers(hash)).isEmpty();
    }

    @Test
    void retainsTheNewestPeersAndSwarmsWithinTheirCapacity() {
        byte[] active = hash(0);
        for (int n = 0; n <= PeerStore.MAX_PEERS_PER_SWARM; n++) {
            store.announce(active, peer(n));
        }
        assertThat(store.peers(active)).hasSize(PeerStore.MAX_PEERS_PER_SWARM)
            .doesNotContain(peer(0)).contains(peer(PeerStore.MAX_PEERS_PER_SWARM));
        for (int n = 1; n < PeerStore.MAX_SWARMS; n++) {
            store.announce(hash(n), peer(n));
        }
        store.announce(active, peer(1));
        store.announce(hash(PeerStore.MAX_SWARMS), peer(1));
        assertThat(store.peers(hash(1))).isEmpty();
        assertThat(store.peers(active)).hasSize(PeerStore.MAX_PEERS_PER_SWARM);
        assertThat(store.count()).isEqualTo(PeerStore.MAX_SWARMS - 1 + PeerStore.MAX_PEERS_PER_SWARM);
    }

    private static byte[] hash(int index) {
        return ByteBuffer.wrap(new byte[20]).putInt(index).array();
    }

    private static InetSocketAddress peer(int index) {
        return new InetSocketAddress("127.0.0.1", 20_000 + index);
    }
}
