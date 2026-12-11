package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The keep-alive policy on an injected clock: a keep-alive after two quiet minutes, dropping silent peers. */
class KeepAliveManagerTest {

    private static final long MINUTE = 60_000;

    private final AtomicLong clock = new AtomicLong(10 * MINUTE);
    private final KeepAliveManager manager = new KeepAliveManager(clock::get, KeepAliveManager.KEEP_ALIVE_AFTER_MS,
            3 * MINUTE);

    private final class FakeLink implements KeepAliveManager.Link {
        final InetSocketAddress address;
        long sentAt = clock.get();
        long receivedAt = clock.get();
        int keepAlives;
        boolean dropped;
        boolean failSend;

        FakeLink(int n) {
            address = new InetSocketAddress("127.0.0." + n, 6881);
        }

        @Override
        public InetSocketAddress address() {
            return address;
        }

        @Override
        public long lastSentAt() {
            return sentAt;
        }

        @Override
        public long lastReceivedAt() {
            return receivedAt;
        }

        @Override
        public void sendKeepAlive() throws IOException {
            if (failSend) {
                throw new IOException("broken pipe");
            }
            keepAlives++;
            sentAt = clock.get();
        }

        @Override
        public void drop() {
            dropped = true;
        }
    }

    @Test
    void aKeepAliveGoesOutOnlyOnceTwoMinutesHavePassedWithNothingSent() {
        FakeLink link = new FakeLink(1);

        clock.addAndGet(2 * MINUTE - 1);
        manager.tick(List.of(link));
        assertThat(link.keepAlives).as("one millisecond short of two minutes").isZero();

        clock.addAndGet(1);
        KeepAliveManager.Round round = manager.tick(List.of(link));

        assertThat(link.keepAlives).isEqualTo(1);
        assertThat(round.keptAlive()).containsExactly(link.address);
        assertThat(link.dropped).isFalse();
    }

    @Test
    void aPeerWeKeepSendingToIsNotPinged() {
        FakeLink busy = new FakeLink(1);
        FakeLink quiet = new FakeLink(2);

        clock.addAndGet(110_000);
        busy.sentAt = clock.get(); // we just sent it a block
        busy.receivedAt = clock.get();
        clock.addAndGet(15_000);
        quiet.receivedAt = clock.get();
        manager.tick(List.of(busy, quiet));

        assertThat(busy.keepAlives).isZero();
        assertThat(quiet.keepAlives).isEqualTo(1);
    }

    @Test
    void aPeerSilentForLongerThanTheTimeoutIsDroppedAndNotPinged() {
        FakeLink silent = new FakeLink(1);
        FakeLink talking = new FakeLink(2);

        clock.addAndGet(3 * MINUTE + 1);
        talking.receivedAt = clock.get() - 5_000;
        KeepAliveManager.Round round = manager.tick(List.of(silent, talking));

        assertThat(silent.dropped).isTrue();
        assertThat(silent.keepAlives).isZero();
        assertThat(round.dropped()).containsExactly(silent.address);
        assertThat(talking.dropped).isFalse();
    }

    @Test
    void aPeerSilentForExactlyTheTimeoutIsKept() {
        FakeLink link = new FakeLink(1);

        clock.addAndGet(3 * MINUTE);
        manager.tick(List.of(link));

        assertThat(link.dropped).isFalse();
    }

    @Test
    void theTimeoutIsConfigurable() {
        KeepAliveManager strict = new KeepAliveManager(clock::get, KeepAliveManager.KEEP_ALIVE_AFTER_MS, 30_000);
        FakeLink link = new FakeLink(1);

        clock.addAndGet(31_000);
        strict.tick(List.of(link));

        assertThat(link.dropped).isTrue();
    }

    @Test
    void aPeerWeCannotSendToIsDropped() {
        FakeLink link = new FakeLink(1);
        link.failSend = true;

        clock.addAndGet(2 * MINUTE);
        KeepAliveManager.Round round = manager.tick(new ArrayList<>(List.of(link)));

        assertThat(link.dropped).isTrue();
        assertThat(round.dropped()).containsExactly(link.address);
    }
}
