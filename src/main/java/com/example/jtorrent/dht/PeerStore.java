package com.example.jtorrent.dht;

import java.net.InetSocketAddress;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Recent peer announcements held by a DHT node, with independent limits for swarms and peers per swarm. */
final class PeerStore {

    static final int MAX_SWARMS = 1024;
    static final int MAX_PEERS_PER_SWARM = 64;
    static final long PEER_TTL_MILLIS = TimeUnit.HOURS.toMillis(1);

    private final LongSupplier clock;
    private final LinkedHashMap<String, LinkedHashMap<InetSocketAddress, Long>> swarms = new LinkedHashMap<>();

    PeerStore(LongSupplier clock) {
        this.clock = clock;
    }

    synchronized void announce(byte[] hash, InetSocketAddress peer) {
        String key = HexFormat.of().formatHex(hash);
        var peers = swarms.remove(key);
        if (peers == null) {
            if (swarms.size() >= MAX_SWARMS) {
                swarms.pollFirstEntry();
            }
            peers = new LinkedHashMap<>();
        }
        long now = clock.getAsLong();
        expire(peers, now);
        peers.putLast(peer, now);
        if (peers.size() > MAX_PEERS_PER_SWARM) {
            peers.pollFirstEntry();
        }
        swarms.putLast(key, peers);
    }

    synchronized List<InetSocketAddress> peers(byte[] hash) {
        String key = HexFormat.of().formatHex(hash);
        var peers = swarms.get(key);
        if (peers == null) {
            return List.of();
        }
        expire(peers, clock.getAsLong());
        if (peers.isEmpty()) {
            swarms.remove(key);
            return List.of();
        }
        return List.copyOf(peers.keySet());
    }

    synchronized int count() {
        long now = clock.getAsLong();
        int count = 0;
        var iterator = swarms.values().iterator();
        while (iterator.hasNext()) {
            var peers = iterator.next();
            expire(peers, now);
            if (peers.isEmpty()) {
                iterator.remove();
            }
            count += peers.size();
        }
        return count;
    }

    private static void expire(LinkedHashMap<InetSocketAddress, Long> peers, long now) {
        while (!peers.isEmpty() && now - peers.firstEntry().getValue() >= PEER_TTL_MILLIS) {
            peers.pollFirstEntry();
        }
    }
}
