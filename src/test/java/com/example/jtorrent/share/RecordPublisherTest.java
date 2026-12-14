package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.jtorrent.core.PeriodicRunner;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.DhtSettings;
import com.example.jtorrent.dht.MutableItem;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RecordPublisherTest {

    @TempDir
    Path tempDir;

    private final List<DhtNode> nodes = new ArrayList<>();
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final AtomicReference<SenderRecord> record = new AtomicReference<>(
            new SenderRecord(List.of("https://relay-one.example"), List.of("203.0.113.9:6881")));
    private NodeIdentity identity;

    @BeforeEach
    void startNetwork() throws Exception {
        identity = new IdentityStore(tempDir).loadOrCreate();
        for (int i = 0; i < 6; i++) {
            DhtNode node = new DhtNode(DhtSettings.loopback().random(new Random(9_100 + i))
                    .requestTimeoutMillis(1_500).bootstrapBackoffMillis(10));
            nodes.add(node);
            if (i > 0) {
                node.bootstrap(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(),
                        nodes.get(i - 1).getPort())));
            }
        }
    }

    @AfterEach
    void tearDown() {
        nodes.forEach(DhtNode::close);
    }

    private RecordPublisher publisher(PeriodicRunner runner) {
        return new RecordPublisher(nodes.get(0), identity, record::get, runner, clock::get);
    }

    private SenderRecord read() {
        MutableItem item = nodes.get(5).getMutable(identity.nodeId(), RecordPublisher.SALT).orElseThrow();
        return SenderRecord.decode(item.value());
    }

    private long readSeq() {
        return nodes.get(5).getMutable(identity.nodeId(), RecordPublisher.SALT).orElseThrow().seq();
    }

    @Test
    void thePublishedRecordIsFoundByAnotherNodeAndSignedByTheSendersKey() {
        RecordPublisher publisher = publisher((period, task) -> () -> { });

        assertThat(publisher.publishNow()).isGreaterThanOrEqualTo(1);

        assertThat(read()).isEqualTo(record.get());
        assertThat(nodes.get(5).getMutable(identity.nodeId(), RecordPublisher.SALT).orElseThrow().key())
                .isEqualTo(identity.nodeId());
    }

    @Test
    void everyPublicationHasAHigherSequenceNumberEvenWithinTheSameSecond() {
        RecordPublisher publisher = publisher((period, task) -> () -> { });

        publisher.publishNow();
        long first = readSeq();
        record.set(new SenderRecord(List.of("https://relay-two.example"), List.of()));
        publisher.publishNow();

        assertThat(readSeq()).isGreaterThan(first);
        assertThat(read().relays()).containsExactly("https://relay-two.example");
    }

    @Test
    void aClockThatWentBackwardsDoesNotLeaveTheOldRecordInPlace() {
        nodes.get(1).putMutable(identity, RecordPublisher.SALT,
                new SenderRecord(List.of("https://stale.example"), List.of()).encode(), 9_000_000L);
        RecordPublisher publisher = publisher((period, task) -> () -> { });

        assertThat(publisher.publishNow()).as("the publisher found the higher sequence number and went past it")
                .isGreaterThanOrEqualTo(1);

        assertThat(readSeq()).isGreaterThan(9_000_000L);
        assertThat(read().relays()).containsExactly("https://relay-one.example");
    }

    @Test
    void aChangeOfRelayIsPublishedStraightAwayInTheBackground() {
        RecordPublisher publisher = publisher((period, task) -> () -> { });
        publisher.publishNow();

        record.set(new SenderRecord(List.of("https://relay-new.example"), List.of("198.51.100.4:6881")));
        publisher.changed();

        await().atMost(Duration.ofSeconds(30)).until(() -> read().relays().equals(List.of("https://relay-new.example")));
    }

    @Test
    void theRecordIsRepublishedEveryHalfHourAndStopsWhenClosed() {
        AtomicReference<Runnable> task = new AtomicReference<>();
        AtomicLong period = new AtomicLong();
        AtomicInteger cancelled = new AtomicInteger();
        RecordPublisher publisher = publisher((millis, run) -> {
            period.set(millis);
            task.set(run);
            return cancelled::incrementAndGet;
        });
        publisher.start();
        assertThat(period).hasValue(30 * 60 * 1000L);
        long before = 0;

        task.get().run();

        assertThat(read()).isEqualTo(record.get());
        before = readSeq();
        task.get().run();
        assertThat(readSeq()).isGreaterThan(before);
        publisher.close();
        assertThat(cancelled).hasValue(1);
    }
}
