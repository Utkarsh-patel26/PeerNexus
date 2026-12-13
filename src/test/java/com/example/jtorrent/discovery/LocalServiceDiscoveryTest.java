package com.example.jtorrent.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LocalServiceDiscoveryTest {

    private static final byte[] HASH = HexFormat.of().parseHex("0123456789abcdef0123456789abcdef01234567");
    private static final byte[] OTHER = HexFormat.of().parseHex("ffffffffffffffffffffffffffffffffffffffff");

    private final LoopbackLsdNetwork network = new LoopbackLsdNetwork();
    private final AtomicLong clock = new AtomicLong(10_000_000L);
    private final List<LocalServiceDiscovery> started = new ArrayList<>();

    /** One node: what it serves, what it found, and its periodic task. */
    private final class Node {
        final LoopbackLsdNetwork.Member transport;
        final Set<String> served = new CopyOnWriteArraySet<>();
        final List<String> found = new CopyOnWriteArrayList<>();
        final AtomicReference<Runnable> periodic = new AtomicReference<>();
        final AtomicLong period = new AtomicLong();
        final LocalServiceDiscovery lsd;

        Node(int port) throws Exception {
            transport = network.join();
            lsd = new LocalServiceDiscovery(List.of(transport), () -> port, this::servedHashes,
                    (hash, peer) -> found.add(HexFormat.of().formatHex(hash) + "@" + peer.getAddress().getHostAddress()
                            + ":" + peer.getPort()), clock::get, (millis, task) -> {
                                period.set(millis);
                                periodic.set(task);
                                return () -> { };
                            }, new Random(port));
            started.add(lsd);
            lsd.start();
        }

        private Collection<byte[]> servedHashes() {
            List<byte[]> hashes = new ArrayList<>();
            served.forEach(h -> hashes.add(HexFormat.of().parseHex(h)));
            return hashes;
        }

        Node serving(byte[] hash) {
            served.add(HexFormat.of().formatHex(hash));
            return this;
        }
    }

    private static String peer(byte[] hash, int port) {
        return HexFormat.of().formatHex(hash) + "@127.0.0.1:" + port;
    }

    @AfterEach
    void tearDown() {
        started.forEach(LocalServiceDiscovery::close);
    }

    @Test
    void twoNodesServingTheSameTorrentFindEachOtherWithTheirListeningPorts() throws Exception {
        Node a = new Node(6001).serving(HASH);
        Node b = new Node(6002).serving(HASH);

        assertThat(a.lsd.announce(HASH)).isTrue();
        clock.addAndGet(LocalServiceDiscovery.MIN_INTERVAL_MILLIS);
        b.lsd.announce(HASH);

        await().atMost(Duration.ofSeconds(10)).until(() -> b.found.contains(peer(HASH, 6001))
                && a.found.contains(peer(HASH, 6002)));
        assertThat(a.found).as("a node never finds itself").doesNotContain(peer(HASH, 6001));
        assertThat(b.found).doesNotContain(peer(HASH, 6002));
    }

    @Test
    void aNewcomerLearnsOfANodeThatAnnouncedLongAgoBecauseThatNodeAnswers() throws Exception {
        Node old = new Node(6011).serving(HASH);
        old.lsd.announce(HASH);
        clock.addAndGet(2 * LocalServiceDiscovery.MIN_INTERVAL_MILLIS);
        Node newcomer = new Node(6012).serving(HASH);

        newcomer.lsd.announce(HASH);

        await().atMost(Duration.ofSeconds(10)).until(() -> newcomer.found.contains(peer(HASH, 6011)));
    }

    @Test
    void aNewcomerArrivingSecondsAfterTheOtherNodesAnnouncementStillHearsAnAnswerButAnswersAreRateLimited()
            throws Exception {
        Node old = new Node(6013).serving(HASH);
        old.lsd.announce(HASH);
        clock.addAndGet(15_000);
        Node newcomer = new Node(6014).serving(HASH);

        newcomer.lsd.announce(HASH);

        await().atMost(Duration.ofSeconds(10)).until(() -> newcomer.found.contains(peer(HASH, 6013)));
        await().atMost(Duration.ofSeconds(10)).until(() -> old.transport.sentCount() == 2);
        Node another = new Node(6015).serving(HASH);
        clock.addAndGet(LocalServiceDiscovery.MIN_INTERVAL_MILLIS);
        another.lsd.announce(HASH);
        await().atMost(Duration.ofSeconds(10)).until(() -> old.found.contains(peer(HASH, 6015)));
        clock.addAndGet(1_000);
        newcomer.transport.sendRaw(new LsdMessage(6014, List.of(HASH), "newcookie").encode(LsdMessage.IPV4_HOST));
        await().pollDelay(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5)).until(() -> true);
        assertThat(old.transport.sentCount()).as("one answer per torrent within ten seconds").isEqualTo(3);
    }

    @Test
    void aNewcomerArrivingOneSecondAfterTheOtherNodeStartedServingHearsAnAnswer() throws Exception {
        Node old = new Node(6016).serving(HASH);
        old.lsd.announce(HASH); // sent before the newcomer was listening
        clock.addAndGet(1_000);
        Node newcomer = new Node(6017).serving(HASH);

        newcomer.lsd.announce(HASH);

        await().atMost(Duration.ofSeconds(10)).until(() -> newcomer.found.contains(peer(HASH, 6016)));
        assertThat(old.transport.sentCount()).as("the announcement and the answer").isEqualTo(2);
    }

    @Test
    void anAnswerToOurOwnAnnouncementIsReportedEvenBeforeTheTorrentCountsAsServed() throws Exception {
        Node old = new Node(6018).serving(HASH);
        Node starting = new Node(6019); // announces while its session is still starting

        starting.lsd.announce(HASH);

        await().atMost(Duration.ofSeconds(10)).until(() -> starting.found.contains(peer(HASH, 6018)));
        assertThat(old.found).contains(peer(HASH, 6019));
    }

    @Test
    void anAnnouncementHeardBeforeServingStartsIsReportedWhenItStarts() throws Exception {
        Node seeder = new Node(6021).serving(HASH);
        Node late = new Node(6022);
        seeder.lsd.announce(HASH);
        await().atMost(Duration.ofSeconds(10)).until(() -> seeder.transport.sentCount() == 1);
        await().pollDelay(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).until(() -> true);
        assertThat(late.found).as("not served yet: nothing reported").isEmpty();

        late.serving(HASH);
        late.lsd.announce(HASH);

        await().atMost(Duration.ofSeconds(10)).until(() -> late.found.contains(peer(HASH, 6021)));
    }

    @Test
    void aTorrentIsAnnouncedAtMostOnceAMinute() throws Exception {
        Node node = new Node(6031).serving(HASH);

        assertThat(node.lsd.announce(HASH)).isTrue();
        assertThat(node.lsd.announce(HASH)).isFalse();
        clock.addAndGet(LocalServiceDiscovery.MIN_INTERVAL_MILLIS - 1);
        assertThat(node.lsd.announce(HASH)).isFalse();
        clock.addAndGet(1);
        assertThat(node.lsd.announce(HASH)).isTrue();

        assertThat(node.transport.sentCount()).isEqualTo(2);
    }

    @Test
    void everyServedTorrentIsAnnouncedEveryFiveMinutes() throws Exception {
        Node node = new Node(6041).serving(HASH).serving(OTHER);
        Node listener = new Node(6042).serving(HASH).serving(OTHER);
        assertThat(node.period).hasValue(5 * 60 * 1000L);

        clock.addAndGet(LocalServiceDiscovery.ANNOUNCE_MILLIS);
        node.periodic.get().run();

        await().atMost(Duration.ofSeconds(10)).until(() -> listener.found.contains(peer(HASH, 6041))
                && listener.found.contains(peer(OTHER, 6041)));
    }

    @Test
    void aTorrentThisNodeDoesNotServeIsNotReported() throws Exception {
        Node a = new Node(6051).serving(OTHER);
        Node b = new Node(6052).serving(HASH);

        b.lsd.announce(HASH);
        a.lsd.announce(OTHER);

        await().atMost(Duration.ofSeconds(10)).until(() -> a.transport.sentCount() == 1
                && b.transport.sentCount() == 1);
        Node witness = new Node(6053).serving(HASH);
        clock.addAndGet(LocalServiceDiscovery.MIN_INTERVAL_MILLIS);
        b.lsd.announce(HASH);
        await().atMost(Duration.ofSeconds(10)).until(() -> witness.found.contains(peer(HASH, 6052)));
        assertThat(a.found).as("a, which serves only OTHER, heard both announcements and reported neither").isEmpty();
        assertThat(b.found).as("b serves only HASH and heard OTHER from a").noneMatch(f -> f.startsWith("ffff"));
    }

    @Test
    void aFloodFromOneAddressIsCutOffAndGarbageIsIgnored() throws Exception {
        Node victim = new Node(6061).serving(HASH);
        LoopbackLsdNetwork.Member attacker = network.join();

        attacker.sendRaw("not an announcement".getBytes(StandardCharsets.US_ASCII));
        for (int port = 1; port <= 200; port++) {
            attacker.sendRaw(new LsdMessage(port, List.of(HASH), "evil").encode(LsdMessage.IPV4_HOST));
        }

        await().atMost(Duration.ofSeconds(10)).until(() -> !victim.found.isEmpty());
        await().pollDelay(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).until(() -> true);
        assertThat(victim.found.size()).as("peers accepted from one address in one burst")
                .isLessThanOrEqualTo(LocalServiceDiscovery.MAX_PER_SOURCE);
        attacker.close();
    }

    @Test
    void afterCloseNothingIsSentOrReported() throws Exception {
        Node node = new Node(6071).serving(HASH);
        node.lsd.close();

        assertThat(node.lsd.announce(HASH)).isFalse();
        node.periodic.get().run();

        assertThat(node.transport.sentCount()).isZero();
    }
}
