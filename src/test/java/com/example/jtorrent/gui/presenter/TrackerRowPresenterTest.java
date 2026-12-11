package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.core.TrackerStatus;
import com.example.jtorrent.core.TrackerStatus.State;
import org.junit.jupiter.api.Test;

/** How a tracker's status is written in the table. */
class TrackerRowPresenterTest {

    @Test
    void aTrackerNotContactedShowsDashesAndNever() {
        TrackerRowPresenter.Row row = TrackerRowPresenter.row(TrackerStatus.notContacted("udp://t:1337"), 10_000);

        assertThat(row.url()).isEqualTo("udp://t:1337");
        assertThat(row.status()).isEqualTo("Not contacted");
        assertThat(row.seeders()).isEqualTo("-");
        assertThat(row.leechers()).isEqualTo("-");
        assertThat(row.peers()).isEqualTo("-");
        assertThat(row.lastAnnounce()).isEqualTo("never");
        assertThat(row.message()).isEmpty();
    }

    @Test
    void aWorkingTrackerShowsItsCountsAndTheAgeOfTheLastAnnounce() {
        TrackerStatus status = new TrackerStatus("http://t/a", State.OK, 12, 34, 50, 100_000, 3, "");

        TrackerRowPresenter.Row row = TrackerRowPresenter.row(status, 165_000);

        assertThat(row.status()).isEqualTo("Working");
        assertThat(row.seeders()).isEqualTo("12");
        assertThat(row.leechers()).isEqualTo("34");
        assertThat(row.peers()).isEqualTo("50");
        assertThat(row.lastAnnounce()).isEqualTo("1m 5s ago");
    }

    @Test
    void aFailedTrackerShowsTheReasonAndTheCountsOfTheLastGoodAnswer() {
        TrackerStatus status = new TrackerStatus("http://t/a", State.FAILED, 5, 6, 1, 99_000, 2, "Connection refused");

        TrackerRowPresenter.Row row = TrackerRowPresenter.row(status, 109_000);

        assertThat(row.status()).isEqualTo("Error");
        assertThat(row.message()).isEqualTo("Connection refused");
        assertThat(row.seeders()).isEqualTo("5");
        assertThat(row.lastAnnounce()).isEqualTo("10s ago");
    }

    @Test
    void ageIsWrittenInSecondsMinutesAndHours() {
        TrackerStatus base = new TrackerStatus("u", State.OK, 0, 0, 0, 0, 1, "");

        assertThat(TrackerRowPresenter.row(base, 0).lastAnnounce()).isEqualTo("0s ago");
        assertThat(TrackerRowPresenter.row(base, 59_000).lastAnnounce()).isEqualTo("59s ago");
        assertThat(TrackerRowPresenter.row(base, 3_600_000).lastAnnounce()).isEqualTo("1h 0m ago");
        assertThat(TrackerRowPresenter.row(base, 7_380_000).lastAnnounce()).isEqualTo("2h 3m ago");
    }
}
