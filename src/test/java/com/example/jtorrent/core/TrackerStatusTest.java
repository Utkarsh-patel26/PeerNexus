package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.tracker.AnnounceResponse;
import com.example.jtorrent.tracker.PeerEndpoint;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The per-tracker status the Trackers tab shows: what was contacted, what it answered, what went wrong. */
class TrackerStatusTest {

    private final AtomicLong clock = new AtomicLong(5_000);
    private AnnounceResponse next;
    private Exception failure;
    private final TrackerAnnouncer announcer = new TrackerAnnouncer(new byte[20], new byte[20], () -> 6881,
            () -> new TrackerAnnouncer.Totals(0, 0, 100), clock::get, (url, request) -> {
                if (failure != null) {
                    throw failure;
                }
                return next;
            });

    private static AnnounceResponse answer(int seeders, int leechers, int peers) {
        List<PeerEndpoint> list = new java.util.ArrayList<>();
        for (int i = 0; i < peers; i++) {
            list.add(new PeerEndpoint(new java.net.InetSocketAddress("127.0.0." + (i + 1), 6881)));
        }
        return new AnnounceResponse(1800, leechers, seeders, list);
    }

    @Test
    void aTrackerNothingWasSentToIsNotContacted() {
        List<TrackerStatus> statuses = announcer.statuses(List.of("http://a/announce", "http://b/announce"));

        assertThat(statuses).extracting(TrackerStatus::url).containsExactly("http://a/announce", "http://b/announce");
        assertThat(statuses).allSatisfy(s -> {
            assertThat(s.state()).isEqualTo(TrackerStatus.State.NOT_CONTACTED);
            assertThat(s.announces()).isZero();
            assertThat(s.lastAnnounceMs()).isEqualTo(-1);
        });
    }

    @Test
    void aGoodAnswerRecordsItsCountsTheTimeAndThePeersReturned() throws Exception {
        next = answer(12, 34, 3);

        announcer.announce("http://a/announce", true, false);
        TrackerStatus status = announcer.statuses(List.of("http://a/announce", "http://b/announce")).get(0);

        assertThat(status.state()).isEqualTo(TrackerStatus.State.OK);
        assertThat(status.seeders()).isEqualTo(12);
        assertThat(status.leechers()).isEqualTo(34);
        assertThat(status.peers()).isEqualTo(3);
        assertThat(status.lastAnnounceMs()).isEqualTo(5_000);
        assertThat(status.announces()).isEqualTo(1);
        assertThat(status.message()).isEmpty();
        assertThat(announcer.statuses(List.of("http://a/announce", "http://b/announce")).get(1).state())
                .as("other trackers are untouched").isEqualTo(TrackerStatus.State.NOT_CONTACTED);
    }

    @Test
    void aFailureReasonFromTheTrackerIsKept() throws Exception {
        next = new AnnounceResponse("torrent not registered");

        announcer.announce("http://a/announce", true, false);
        TrackerStatus status = announcer.statuses(List.of("http://a/announce")).get(0);

        assertThat(status.state()).isEqualTo(TrackerStatus.State.FAILED);
        assertThat(status.message()).isEqualTo("torrent not registered");
        assertThat(status.announces()).isEqualTo(1);
    }

    @Test
    void anUnreachableTrackerShowsTheErrorAndKeepsTheLastGoodCounts() throws Exception {
        next = answer(5, 6, 1);
        announcer.announce("http://a/announce", true, false);
        clock.addAndGet(60_000);
        failure = new IOException("Connection refused");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> announcer.announce("http://a/announce", true, true))
                .isInstanceOf(IOException.class);
        TrackerStatus status = announcer.statuses(List.of("http://a/announce")).get(0);

        assertThat(status.state()).isEqualTo(TrackerStatus.State.FAILED);
        assertThat(status.message()).contains("Connection refused");
        assertThat(status.seeders()).isEqualTo(5);
        assertThat(status.announces()).isEqualTo(2);
        assertThat(status.lastAnnounceMs()).isEqualTo(65_000);
    }
}
