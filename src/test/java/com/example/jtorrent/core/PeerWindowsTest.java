package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import org.junit.jupiter.api.Test;

/** The number of requests kept in flight to a peer follows what the peer can carry. */
class PeerWindowsTest {

    private static final InetSocketAddress PEER = new InetSocketAddress("10.0.0.1", 6881);
    private static final long MS = 1_000_000L;

    private final long[] nanos = {0};

    private PeerWindows windows(int initial, long maxTimeout) {
        return new PeerWindows(() -> initial, () -> nanos[0], () -> maxTimeout);
    }

    /** The peer sends {@code blocks} blocks, one every {@code gapMillis}, each taking {@code rttMillis}. */
    private void feed(PeerWindows windows, int blocks, long gapMillis, long rttMillis) {
        for (int i = 0; i < blocks; i++) {
            nanos[0] += gapMillis * MS;
            windows.onBlock(PEER, PeerWindows.BLOCK, rttMillis);
        }
    }

    @Test
    void samplingWorksBeforeTheClockOriginAndAcrossWraparound() {
        for (long origin : new long[] {-60000 * MS, Long.MAX_VALUE - 100 * MS}) {
            nanos[0] = origin;
            PeerWindows windows = windows(8, 15_000);
            feed(windows, 51, 5, 100);
            assertThat(windows.sizeFor(PEER)).isEqualTo(16);
        }
    }

    @Test
    void aTimeoutCannotIncreaseASmallInitialQueue() {
        PeerWindows windows = windows(2, 15_000);
        windows.onTimeout(PEER);
        assertThat(windows.sizeFor(PEER)).isEqualTo(2);
        windows.setPeerQueueLimit(PEER, 1);
        feed(windows, 100, 5, 100);
        assertThat(windows.sizeFor(PEER)).isEqualTo(1);
        windows.setPeerQueueLimit(PEER, 40);
        assertThat(windows.sizeFor(PEER)).isEqualTo(1);
    }

    @Test
    void aNewPeerStartsAtExactlyTheConfiguredSize() {
        assertThat(windows(15, 15_000).sizeFor(PEER)).isEqualTo(15);
        assertThat(windows(2, 15_000).sizeFor(PEER)).isEqualTo(2);
        assertThat(windows(0, 15_000).sizeFor(PEER)).as("at least one").isEqualTo(1);
    }

    @Test
    void theWindowGrowsWhileThePeerKeepsUpAndSettlesAtTheBandwidthDelayProduct() {
        PeerWindows windows = windows(8, 15_000);
        // 5 ms per block is 3.2 MB/s; with a round trip of 100 ms that is 20 blocks in flight to fill the pipe
        int start = windows.sizeFor(PEER);

        feed(windows, 400, 5, 100);

        int settled = windows.sizeFor(PEER);
        assertThat(settled).as("grew from %d", start).isGreaterThan(start);
        assertThat(settled).as("at least the bandwidth-delay product of 20 blocks").isGreaterThanOrEqualTo(20);
        assertThat(settled).as("not wildly more than twice that, plus a little").isLessThanOrEqualTo(60);
        feed(windows, 400, 5, 100);
        assertThat(windows.sizeFor(PEER)).as("and stays there").isEqualTo(settled);
    }

    @Test
    void theFirstRoundTripThatReturnsAWholeWindowDoublesIt() {
        PeerWindows windows = windows(8, 15_000);

        feed(windows, 49, 5, 100);
        assertThat(windows.sizeFor(PEER)).as("no rate measured yet").isEqualTo(8);
        feed(windows, 2, 5, 100); // the rate is first measured after a quarter of a second

        assertThat(windows.sizeFor(PEER)).isEqualTo(16);
    }

    @Test
    void aSlowPeerKeepsASmallWindow() {
        PeerWindows windows = windows(15, 15_000);

        // 160 ms per block is 100 KB/s, round trip 40 ms: less than one block fills the pipe
        feed(windows, 300, 160, 40);

        assertThat(windows.sizeFor(PEER)).isLessThanOrEqualTo(15);
    }

    @Test
    void theDelayOurOwnRequestsCauseDoesNotInflateTheWindow() {
        PeerWindows windows = windows(8, 15_000);
        feed(windows, 300, 5, 100); // settles
        int settled = windows.sizeFor(PEER);

        feed(windows, 300, 5, 400); // the same rate, but each block now waits behind others: queueing, not distance

        assertThat(windows.sizeFor(PEER)).as("the same rate needs the same window").isLessThanOrEqualTo(settled * 2);
    }

    @Test
    void whatThePeerSaysItCanQueueIsALimit() {
        PeerWindows windows = windows(8, 15_000);
        windows.setPeerQueueLimit(PEER, 10);

        feed(windows, 600, 2, 100);

        assertThat(windows.sizeFor(PEER)).isLessThanOrEqualTo(10);
        windows.setPeerQueueLimit(PEER, 0);
        windows.setPeerQueueLimit(PEER, -5);
        assertThat(windows.sizeFor(PEER)).as("nonsense is ignored").isLessThanOrEqualTo(10);
    }

    @Test
    void noPeerIsAllowedMoreThanTheCeiling() {
        PeerWindows windows = windows(8, 15_000);
        windows.setPeerQueueLimit(PEER, 100_000);

        feed(windows, 2000, 1, 400);

        assertThat(windows.sizeFor(PEER)).isLessThanOrEqualTo(PeerWindows.CEILING);
    }

    @Test
    void aTimeoutHalvesTheWindowAndNeverGoesBelowTheFloor() {
        PeerWindows windows = windows(40, 15_000);

        windows.onTimeout(PEER);
        assertThat(windows.sizeFor(PEER)).isEqualTo(20);
        windows.onTimeout(PEER);
        windows.onTimeout(PEER);
        windows.onTimeout(PEER);
        windows.onTimeout(PEER);
        assertThat(windows.sizeFor(PEER)).isEqualTo(PeerWindows.FLOOR);
    }

    @Test
    void theRequestTimeoutFollowsThePeerButNeverPassesTheConfiguredLimit() {
        PeerWindows windows = windows(15, 15_000);
        assertThat(windows.timeoutMillisFor(PEER)).as("unknown peer: the configured limit").isEqualTo(15_000);

        feed(windows, 50, 5, 100);
        assertThat(windows.timeoutMillisFor(PEER)).as("a quick peer gets the short minimum").isEqualTo(3000);

        PeerWindows slow = windows(15, 15_000);
        feed(slow, 50, 5, 2000);
        assertThat(slow.timeoutMillisFor(PEER)).as("four round trips and a second").isEqualTo(9000);

        PeerWindows capped = windows(15, 5000);
        feed(capped, 50, 5, 2000);
        assertThat(capped.timeoutMillisFor(PEER)).as("never above the configured limit").isEqualTo(5000);
    }

    @Test
    void aPeerThatLeftIsForgotten() {
        PeerWindows windows = windows(8, 15_000);
        feed(windows, 400, 5, 100);

        windows.forget(PEER);

        assertThat(windows.sizeFor(PEER)).isEqualTo(8);
    }
}
