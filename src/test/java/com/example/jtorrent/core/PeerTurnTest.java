package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** A good peer is kept, a silent one is left, and one that makes us wait is kept while nobody else needs the place. */
class PeerTurnTest {

    private static final long SECOND = 1000;

    @Test
    void aPeerThatDeliversIsKeptForHoursAlsoWhenOthersWait() {
        PeerTurn turn = new PeerTurn(0);
        for (long now = 0; now < 3 * 3600 * SECOND; now += 5 * SECOND) {
            assertThat(turn.over(now, true, false, true)).as("after %d s", now / SECOND).isFalse();
            turn.blockArrived(now);
            assertThat(turn.quiet(now + 500)).isFalse();
        }
    }

    @Test
    void aPeerThatWasAskedAndGivesNothingIsLeft() {
        PeerTurn never = new PeerTurn(0);
        assertThat(never.over(59 * SECOND, true, false, false)).isFalse();
        assertThat(never.over(61 * SECOND, true, false, false)).isTrue();

        PeerTurn stopped = new PeerTurn(0);
        stopped.blockArrived(100 * SECOND);
        assertThat(stopped.over(129 * SECOND, true, false, false)).isFalse();
        assertThat(stopped.over(131 * SECOND, true, false, false)).isTrue();
    }

    @Test
    void aPeerThatMakesUsWaitIsKeptUntilSomebodyElseCouldUseThePlace() {
        PeerTurn turn = new PeerTurn(0);
        assertThat(turn.over(300 * SECOND, false, false, false)).isFalse();
        assertThat(turn.over(301 * SECOND, false, false, true)).as("others are waiting").isTrue();
        assertThat(turn.over(301 * SECOND, false, true, false)).as("it failed too often").isTrue();
        assertThat(turn.over(601 * SECOND, false, false, false)).as("not for ever").isTrue();
    }

    @Test
    void afterALongWaitThePeerHasTimeToAnswerTheFirstRequests() {
        PeerTurn turn = new PeerTurn(0);
        turn.blockArrived(0);
        assertThat(turn.over(200 * SECOND, false, false, false)).isFalse();
        assertThat(turn.over(201 * SECOND, true, false, true)).as("asked a second ago").isFalse();
        assertThat(turn.over(231 * SECOND, true, false, true)).isTrue();
    }
}
