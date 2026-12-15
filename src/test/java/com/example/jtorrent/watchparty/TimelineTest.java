package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TimelineTest {

    @Test
    void aPlayingLineMovesWithTheHostsTimeAtItsSpeed() {
        Timeline line = new Timeline(1, true, 10_000, 5_000, 1.5);

        assertThat(line.positionAt(5_000)).isEqualTo(10_000);
        assertThat(line.positionAt(7_000)).isEqualTo(13_000);
    }

    @Test
    void aPausedLineStaysWhereItIs() {
        Timeline line = new Timeline(2, false, 42_000, 5_000, 1.0);

        assertThat(line.positionAt(50_000)).isEqualTo(42_000);
    }

    @Test
    void beforeALineStartsItIsAtItsStartingPlace() {
        Timeline line = new Timeline(3, true, 9_000, 20_000, 1.0);

        assertThat(line.positionAt(10_000)).isEqualTo(9_000);
    }

    @Test
    void thePositionIsNeverBelowZero() {
        assertThat(new Timeline(4, true, -5, 0, 1.0).positionAt(0)).isZero();
        assertThat(Timeline.initial().positionAt(1_000_000)).isZero();
    }
}
