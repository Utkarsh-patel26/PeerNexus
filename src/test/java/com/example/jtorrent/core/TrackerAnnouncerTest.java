package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.tracker.AnnounceRequest;
import com.example.jtorrent.tracker.AnnounceResponse;
import com.example.jtorrent.tracker.PeerEndpoint;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TrackerAnnouncerTest {

    private static final String TRACKER = "http://tracker.test/announce";
    private static final String OTHER_TRACKER = "udp://other.test:1337/announce";

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final List<AnnounceRequest> sent = new ArrayList<>();
    private final AtomicBoolean failNext = new AtomicBoolean(false);
    private volatile int interval = 1800;
    private volatile int minInterval = 0;
    private volatile boolean trackerFailure = false;
    private volatile TrackerAnnouncer.Totals totals = new TrackerAnnouncer.Totals(0, 0, 49_152);
    private TrackerAnnouncer announcer;

    @BeforeEach
    void setUp() {
        TrackerAnnouncer.Transport transport = (url, request) -> {
            if (failNext.getAndSet(false)) {
                throw new IOException("tracker unreachable");
            }
            sent.add(request);
            if (trackerFailure) {
                return new AnnounceResponse("overloaded");
            }
            return new AnnounceResponse(interval, minInterval, 3, 7,
                    List.of(new PeerEndpoint(new java.net.InetSocketAddress("127.0.0.1", 6881))));
        };
        announcer = new TrackerAnnouncer(new byte[20], new byte[20], () -> 6881, () -> totals,
                now::get, transport);
    }

    private static long sec(long seconds) {
        return seconds * 1000;
    }

    private List<AnnounceRequest.Event> events() {
        return sent.stream().map(AnnounceRequest::event).toList();
    }

    @Test
    void firstAnnounceIsStartedAndCarriesTheRealTotals() throws Exception {
        totals = new TrackerAnnouncer.Totals(1_234, 5_678, 40_000);

        var result = announcer.announce(TRACKER, false, false);

        assertThat(result.announced()).isTrue();
        assertThat(result.peers()).hasSize(1);
        assertThat(result.seeders()).isEqualTo(7);
        assertThat(result.leechers()).isEqualTo(3);
        assertThat(events()).containsExactly(AnnounceRequest.Event.STARTED);
        assertThat(sent.get(0).uploaded()).isEqualTo(1_234);
        assertThat(sent.get(0).downloaded()).isEqualTo(5_678);
        assertThat(sent.get(0).left()).isEqualTo(40_000);
        assertThat(sent.get(0).port()).isEqualTo(6881);
    }

    @Test
    void reAnnounceBeforeTheIntervalSendsNothing() throws Exception {
        announcer.announce(TRACKER, false, false);
        now.addAndGet(sec(1799));

        var result = announcer.announce(TRACKER, false, false);

        assertThat(result.announced()).isFalse();
        assertThat(sent).hasSize(1);
    }

    @Test
    void regularReAnnounceAfterTheIntervalCarriesNoEvent() throws Exception {
        announcer.announce(TRACKER, false, false);
        now.addAndGet(sec(1800));
        totals = new TrackerAnnouncer.Totals(900, 2_000, 47_152);

        var result = announcer.announce(TRACKER, false, false);

        assertThat(result.announced()).isTrue();
        assertThat(events()).containsExactly(AnnounceRequest.Event.STARTED, AnnounceRequest.Event.NONE);
        assertThat(sent.get(1).uploaded()).isEqualTo(900);
        assertThat(sent.get(1).downloaded()).isEqualTo(2_000);
        assertThat(sent.get(1).left()).isEqualTo(47_152);
    }

    @Test
    void theTrackersOwnIntervalIsHonoured() throws Exception {
        interval = 300;
        announcer.announce(TRACKER, false, false);

        now.addAndGet(sec(299));
        assertThat(announcer.announce(TRACKER, false, false).announced()).isFalse();
        now.addAndGet(sec(1));
        assertThat(announcer.announce(TRACKER, false, false).announced()).isTrue();
    }

    @Test
    void whenPeersAreNeededMinIntervalIsStillRespected() throws Exception {
        interval = 1800;
        minInterval = 120;
        announcer.announce(TRACKER, false, false);

        now.addAndGet(sec(119));
        assertThat(announcer.announce(TRACKER, true, false).announced()).isFalse();
        now.addAndGet(sec(1));
        assertThat(announcer.announce(TRACKER, true, false).announced()).isTrue();
        assertThat(events()).containsExactly(AnnounceRequest.Event.STARTED, AnnounceRequest.Event.NONE);
    }

    @Test
    void neverReAnnouncesFasterThanTheFloorEvenWithoutMinInterval() throws Exception {
        minInterval = 0;
        announcer.announce(TRACKER, false, false);

        now.addAndGet(sec(5));

        assertThat(announcer.announce(TRACKER, true, false).announced()).isFalse();
        now.addAndGet(sec(TrackerAnnouncer.MIN_RETRY_SECONDS));
        assertThat(announcer.announce(TRACKER, true, false).announced()).isTrue();
    }

    @Test
    void forcedAnnounceIgnoresTiming() throws Exception {
        announcer.announce(TRACKER, false, false);

        var result = announcer.announce(TRACKER, true, true);

        assertThat(result.announced()).isTrue();
        assertThat(events()).containsExactly(AnnounceRequest.Event.STARTED, AnnounceRequest.Event.NONE);
    }

    @Test
    void completedIsSentExactlyOnceWithNothingLeft() throws Exception {
        announcer.announce(TRACKER, false, false);
        totals = new TrackerAnnouncer.Totals(10, 49_152, 0);

        announcer.announceCompleted(List.of(TRACKER));
        announcer.announceCompleted(List.of(TRACKER));

        assertThat(events()).containsExactly(AnnounceRequest.Event.STARTED, AnnounceRequest.Event.COMPLETED);
        assertThat(sent.get(1).left()).isZero();
        assertThat(sent.get(1).downloaded()).isEqualTo(49_152);
    }

    @Test
    void stoppedIsSentOnceAfterStartedAndNeverBefore() throws Exception {
        announcer.announceStopped(List.of(TRACKER));
        assertThat(sent).as("never started, so nothing to stop").isEmpty();

        announcer.announce(TRACKER, false, false);
        totals = new TrackerAnnouncer.Totals(777, 100, 49_052);
        announcer.announceStopped(List.of(TRACKER));
        announcer.announceStopped(List.of(TRACKER));

        assertThat(events()).containsExactly(AnnounceRequest.Event.STARTED, AnnounceRequest.Event.STOPPED);
        assertThat(sent.get(1).uploaded()).isEqualTo(777);
    }

    @Test
    void eachTrackerGetsItsOwnStartedAndStopped() throws Exception {
        announcer.announce(TRACKER, false, false);
        announcer.announce(OTHER_TRACKER, false, false);

        announcer.announceStopped(List.of(TRACKER, OTHER_TRACKER));

        assertThat(events()).containsExactly(AnnounceRequest.Event.STARTED, AnnounceRequest.Event.STARTED,
                AnnounceRequest.Event.STOPPED, AnnounceRequest.Event.STOPPED);
    }

    @Test
    void aFailedFirstAnnounceIsRetriedAsStarted() throws Exception {
        failNext.set(true);
        try {
            announcer.announce(TRACKER, false, false);
        } catch (IOException expected) {
            assertThat(expected).hasMessageContaining("unreachable");
        }
        now.addAndGet(sec(TrackerAnnouncer.MIN_RETRY_SECONDS));

        announcer.announce(TRACKER, false, false);

        assertThat(events()).containsExactly(AnnounceRequest.Event.STARTED);
    }

    @Test
    void aTrackerFailureResponseDoesNotCountAsStarted() throws Exception {
        trackerFailure = true;
        var failed = announcer.announce(TRACKER, false, false);
        assertThat(failed.peers()).isEmpty();

        trackerFailure = false;
        now.addAndGet(sec(TrackerAnnouncer.MIN_RETRY_SECONDS));
        announcer.announce(TRACKER, false, false);
        announcer.announceStopped(List.of(TRACKER));

        assertThat(events()).containsExactly(AnnounceRequest.Event.STARTED, AnnounceRequest.Event.STARTED,
                AnnounceRequest.Event.STOPPED);
    }
}
