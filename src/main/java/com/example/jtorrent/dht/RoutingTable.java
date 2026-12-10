package com.example.jtorrent.dht;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;

/**
 * Kademlia routing table: 160 k-buckets of K=8 contacts, least-recently-seen first.
 * Bucket {@code i} holds the contacts whose highest differing bit from our id is bit {@code i}
 * (counted from the least significant end), i.e. distance in [2^i, 2^(i+1)).
 */
final class RoutingTable {

    static final int K = 8;
    static final int BUCKETS = 160;
    static final long REFRESH_AFTER_MILLIS = 15 * 60 * 1000L;

    /** Checks whether a contact still answers. */
    @FunctionalInterface
    interface Pinger {
        CompletableFuture<Boolean> ping(Contact contact);
    }

    private static final class Bucket {
        /** Head is the least recently seen contact, tail the most recent. */
        final LinkedList<Contact> contacts = new LinkedList<>();
        long lastTouched;
        Contact waitingForPing;
    }

    private final byte[] ownId;
    private final LongSupplier clock;
    private final Pinger pinger;
    private final Bucket[] buckets = new Bucket[BUCKETS];

    RoutingTable(byte[] ownId, LongSupplier clock, Pinger pinger) {
        this.ownId = ownId.clone();
        this.clock = clock;
        this.pinger = pinger;
        for (int i = 0; i < BUCKETS; i++) {
            buckets[i] = new Bucket();
        }
    }

    /**
     * Index of the bucket for {@code other}: its highest differing bit from {@code own}.
     *
     * @return 0..159, or -1 when the ids are identical
     */
    static int bucketIndex(byte[] own, byte[] other) {
        for (int i = 0; i < 20; i++) {
            int diff = (own[i] ^ other[i]) & 0xFF;
            if (diff != 0) {
                int highestBit = 31 - Integer.numberOfLeadingZeros(diff);
                return (19 - i) * 8 + highestBit;
            }
        }
        return -1;
    }

    /** Compare {@code a} and {@code b} by XOR distance to {@code target} (negative: a is closer). */
    static int compareDistance(byte[] a, byte[] b, byte[] target) {
        for (int i = 0; i < 20; i++) {
            int da = (a[i] ^ target[i]) & 0xFF;
            int db = (b[i] ^ target[i]) & 0xFF;
            if (da != db) {
                return Integer.compare(da, db);
            }
        }
        return 0;
    }

    /** A random id that falls into the given bucket of {@code own}. */
    static byte[] randomIdInBucket(byte[] own, int bucket, RandomGenerator random) {
        byte[] id = own.clone();
        int byteIndex = 19 - bucket / 8;
        int bit = bucket % 8;
        id[byteIndex] ^= (byte) (1 << bit);
        int lowerMask = (1 << bit) - 1;
        id[byteIndex] = (byte) ((id[byteIndex] & ~lowerMask) | (random.nextInt(256) & lowerMask));
        for (int i = byteIndex + 1; i < 20; i++) {
            id[i] = (byte) random.nextInt(256);
        }
        return id;
    }

    /**
     * Record that a contact was seen (it answered us, or sent us a query).
     * A full bucket pings its least recently seen contact first and only replaces it if it is dead.
     */
    synchronized void seen(byte[] id, InetSocketAddress address) {
        int index = bucketIndex(ownId, id);
        if (index < 0) {
            return;
        }
        Bucket bucket = buckets[index];
        long now = clock.getAsLong();

        for (Iterator<Contact> it = bucket.contacts.iterator(); it.hasNext();) {
            Contact existing = it.next();
            if (Arrays.equals(existing.id, id)) {
                it.remove();
                Contact refreshed = new Contact(id, address);
                refreshed.lastSeen = now;
                bucket.contacts.addLast(refreshed);
                bucket.lastTouched = now;
                return;
            }
        }

        Contact contact = new Contact(id, address);
        contact.lastSeen = now;
        if (bucket.contacts.size() < K) {
            bucket.contacts.addLast(contact);
            bucket.lastTouched = now;
            return;
        }

        if (bucket.waitingForPing != null) {
            return; // one replacement candidate per bucket at a time
        }
        bucket.waitingForPing = contact;
        Contact oldest = bucket.contacts.getFirst();
        pinger.ping(oldest).whenComplete((alive, error) -> resolveEviction(index, oldest,
                Boolean.TRUE.equals(alive) && error == null));
    }

    private synchronized void resolveEviction(int index, Contact oldest, boolean alive) {
        Bucket bucket = buckets[index];
        Contact candidate = bucket.waitingForPing;
        bucket.waitingForPing = null;
        long now = clock.getAsLong();
        if (alive) {
            if (bucket.contacts.remove(oldest)) {
                oldest.lastSeen = now;
                bucket.contacts.addLast(oldest);
            }
            bucket.lastTouched = now;
        } else if (candidate != null) {
            bucket.contacts.remove(oldest);
            candidate.lastSeen = now;
            bucket.contacts.addLast(candidate);
            bucket.lastTouched = now;
        }
    }

    synchronized void remove(byte[] id) {
        int index = bucketIndex(ownId, id);
        if (index >= 0) {
            buckets[index].contacts.removeIf(c -> Arrays.equals(c.id, id));
        }
    }

    /** The {@code count} contacts closest to {@code target}, nearest first. */
    synchronized List<Contact> closest(byte[] target, int count) {
        List<Contact> all = all();
        all.sort(Comparator.comparing((Contact c) -> c.id, (a, b) -> compareDistance(a, b, target)));
        return new ArrayList<>(all.subList(0, Math.min(count, all.size())));
    }

    synchronized List<Contact> all() {
        List<Contact> all = new ArrayList<>();
        for (Bucket bucket : buckets) {
            all.addAll(bucket.contacts);
        }
        return all;
    }

    synchronized int size() {
        int size = 0;
        for (Bucket bucket : buckets) {
            size += bucket.contacts.size();
        }
        return size;
    }

    /** Non-empty buckets nothing has happened in for 15 minutes. */
    synchronized List<Integer> staleBuckets() {
        long now = clock.getAsLong();
        List<Integer> stale = new ArrayList<>();
        for (int i = 0; i < BUCKETS; i++) {
            Bucket bucket = buckets[i];
            if (!bucket.contacts.isEmpty() && now - bucket.lastTouched >= REFRESH_AFTER_MILLIS) {
                stale.add(i);
            }
        }
        return stale;
    }

    /** Mark a bucket as just refreshed. */
    synchronized void touchBucket(int index) {
        buckets[index].lastTouched = clock.getAsLong();
    }
}
