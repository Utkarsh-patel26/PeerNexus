package com.example.jtorrent.dht;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RoutingTableTest {

    private static final long MINUTE = 60_000;

    private final byte[] own = new byte[20];
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final List<Contact> pinged = new ArrayList<>();
    private final List<CompletableFuture<Boolean>> pings = new ArrayList<>();
    private final RoutingTable table = new RoutingTable(own, now::get, contact -> {
        pinged.add(contact);
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        pings.add(answer);
        return answer;
    });

    /** An id whose highest differing bit from {@code own} is {@code bucket}; {@code n} varies the low bits. */
    private byte[] idInBucket(int bucket, int n) {
        byte[] id = own.clone();
        id[19 - bucket / 8] ^= (byte) (1 << (bucket % 8));
        id[19] ^= (byte) n;
        id[18] ^= (byte) (n >> 8);
        return id;
    }

    private static InetSocketAddress addr(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }

    private void fillBucket(int bucket) {
        for (int n = 1; n <= RoutingTable.K; n++) {
            table.seen(idInBucket(bucket, n), addr(10_000 + n));
        }
    }

    // ---- distance and bucket index ----

    @Test
    void bucketIndexIsTheHighestDifferingBit() {
        byte[] other = own.clone();
        assertThat(RoutingTable.bucketIndex(own, other)).as("identical id").isEqualTo(-1);

        other[19] = 1;
        assertThat(RoutingTable.bucketIndex(own, other)).isEqualTo(0);
        other[19] = (byte) 0x80;
        assertThat(RoutingTable.bucketIndex(own, other)).isEqualTo(7);
        other[19] = 0;
        other[18] = 1;
        assertThat(RoutingTable.bucketIndex(own, other)).isEqualTo(8);
        other = own.clone();
        other[0] = (byte) 0x80;
        assertThat(RoutingTable.bucketIndex(own, other)).isEqualTo(159);
        other[19] = (byte) 0xFF; // lower bits do not matter
        assertThat(RoutingTable.bucketIndex(own, other)).isEqualTo(159);
    }

    @Test
    void xorDistanceOrdersNodesByHighestDifferingBitFirst() {
        byte[] target = new byte[20];
        byte[] near = target.clone();
        near[19] = 5;
        byte[] mid = target.clone();
        mid[10] = 1;
        byte[] far = target.clone();
        far[0] = (byte) 0x80;

        assertThat(RoutingTable.compareDistance(near, mid, target)).isNegative();
        assertThat(RoutingTable.compareDistance(mid, far, target)).isNegative();
        assertThat(RoutingTable.compareDistance(far, near, target)).isPositive();
        assertThat(RoutingTable.compareDistance(mid, mid.clone(), target)).isZero();
    }

    @Test
    void distanceIsMeasuredToTheTargetNotToZero() {
        byte[] target = new byte[20];
        target[0] = (byte) 0xF0;
        byte[] a = target.clone();
        a[19] = 1; // distance 1
        byte[] b = new byte[20]; // distance 0xF0.. from target

        assertThat(RoutingTable.compareDistance(a, b, target)).isNegative();
    }

    @Test
    void closestReturnsTheRequestedNumberSortedByDistance() {
        Random random = new Random(1);
        for (int i = 0; i < 60; i++) {
            byte[] id = new byte[20];
            random.nextBytes(id);
            table.seen(id, addr(20_000 + i));
        }
        byte[] target = new byte[20];
        random.nextBytes(target);

        List<Contact> closest = table.closest(target, 8);

        assertThat(closest).hasSize(8);
        for (int i = 1; i < closest.size(); i++) {
            assertThat(RoutingTable.compareDistance(closest.get(i - 1).id, closest.get(i).id, target))
                    .isNegative();
        }
        BigInteger worstReturned = new BigInteger(1, xor(closest.get(7).id, target));
        for (Contact c : table.all()) {
            if (closest.stream().noneMatch(x -> Arrays.equals(x.id, c.id))) {
                assertThat(new BigInteger(1, xor(c.id, target))).isGreaterThan(worstReturned);
            }
        }
    }

    private static byte[] xor(byte[] a, byte[] b) {
        byte[] out = new byte[20];
        for (int i = 0; i < 20; i++) {
            out[i] = (byte) (a[i] ^ b[i]);
        }
        return out;
    }

    @Test
    void ownIdIsNeverStored() {
        table.seen(own.clone(), addr(1));

        assertThat(table.size()).isZero();
    }

    @Test
    void randomIdInBucketLandsInThatBucket() {
        Random random = new Random(3);
        for (int bucket : new int[] {0, 1, 7, 8, 63, 100, 158, 159}) {
            byte[] id = RoutingTable.randomIdInBucket(own, bucket, random);
            assertThat(RoutingTable.bucketIndex(own, id)).as("bucket %d", bucket).isEqualTo(bucket);
        }
    }

    // ---- buckets: capacity, eviction ----

    @Test
    void aBucketHoldsAtMostKContactsAndAskingAboutTheOldestComesFirst() {
        fillBucket(100);
        assertThat(table.size()).isEqualTo(8);

        table.seen(idInBucket(100, 9), addr(10_009));

        assertThat(table.size()).as("full bucket does not grow").isEqualTo(8);
        assertThat(pinged).as("the least recently seen contact is pinged before any replacement")
                .hasSize(1);
        assertThat(pinged.get(0).id).isEqualTo(idInBucket(100, 1));
    }

    @Test
    void anOldContactThatAnswersIsKeptAndTheNewcomerIsDropped() {
        fillBucket(100);
        table.seen(idInBucket(100, 9), addr(10_009));

        pings.get(0).complete(true);

        assertThat(table.all()).extracting(c -> c.id)
                .anyMatch(id -> Arrays.equals(id, idInBucket(100, 1)))
                .noneMatch(id -> Arrays.equals(id, idInBucket(100, 9)));
        assertThat(table.size()).isEqualTo(8);
    }

    @Test
    void anOldContactThatDoesNotAnswerIsReplacedByTheNewcomer() {
        fillBucket(100);
        table.seen(idInBucket(100, 9), addr(10_009));

        pings.get(0).complete(false);

        assertThat(table.all()).extracting(c -> c.id)
                .anyMatch(id -> Arrays.equals(id, idInBucket(100, 9)))
                .noneMatch(id -> Arrays.equals(id, idInBucket(100, 1)));
        assertThat(table.size()).isEqualTo(8);
    }

    @Test
    void aContactThatTimesOutExceptionallyCountsAsDead() {
        fillBucket(100);
        table.seen(idInBucket(100, 9), addr(10_009));

        pings.get(0).completeExceptionally(new java.util.concurrent.TimeoutException());

        assertThat(table.all()).extracting(c -> c.id)
                .anyMatch(id -> Arrays.equals(id, idInBucket(100, 9)));
    }

    @Test
    void seeingAContactAgainMovesItToTheMostRecentEnd() {
        fillBucket(100);
        table.seen(idInBucket(100, 1), addr(10_001)); // refresh the oldest

        table.seen(idInBucket(100, 9), addr(10_009));

        assertThat(pinged).hasSize(1);
        assertThat(pinged.get(0).id).as("now contact 2 is the least recently seen")
                .isEqualTo(idInBucket(100, 2));
    }

    @Test
    void whileAPingIsPendingFurtherNewcomersAreNotQueuedForThatBucket() {
        fillBucket(100);
        table.seen(idInBucket(100, 9), addr(10_009));
        table.seen(idInBucket(100, 10), addr(10_010));

        assertThat(pinged).hasSize(1);
    }

    @Test
    void fullBucketDoesNotAffectOtherBuckets() {
        fillBucket(100);

        table.seen(idInBucket(101, 1), addr(30_000));

        assertThat(table.size()).isEqualTo(9);
        assertThat(pinged).isEmpty();
    }

    // ---- refresh ----

    @Test
    void bucketsUntouchedForFifteenMinutesAreStale() {
        table.seen(idInBucket(10, 1), addr(1));
        table.seen(idInBucket(50, 1), addr(2));
        now.addAndGet(14 * MINUTE);
        assertThat(table.staleBuckets()).isEmpty();

        table.seen(idInBucket(50, 2), addr(3)); // touches bucket 50
        now.addAndGet(2 * MINUTE);

        assertThat(table.staleBuckets()).containsExactly(10);
    }

    @Test
    void refreshingABucketMakesItFreshAgain() {
        table.seen(idInBucket(10, 1), addr(1));
        now.addAndGet(16 * MINUTE);
        assertThat(table.staleBuckets()).containsExactly(10);

        table.touchBucket(10);

        assertThat(table.staleBuckets()).isEmpty();
    }

    @Test
    void emptyBucketsAreNeverStale() {
        now.addAndGet(60 * MINUTE);

        assertThat(table.staleBuckets()).isEmpty();
    }

    @Test
    void removeTakesAContactOut() {
        byte[] id = idInBucket(30, 1);
        table.seen(id, addr(1));

        table.remove(id);

        assertThat(table.size()).isZero();
    }
}
