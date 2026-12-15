package com.example.jtorrent.watchparty;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.watchparty.DriftController.Action;
import org.junit.jupiter.api.Test;

class DriftControllerTest {

    private static double speed(Action action) {
        return ((Action.Speed) action).speed();
    }

    @Test
    void aPlayerInsideTheDeadBandPlaysAtTheHostsSpeed() {
        assertThat(speed(DriftController.decide(10_000, 10_000, 1.0))).isEqualTo(1.0);
        assertThat(speed(DriftController.decide(10_025, 10_000, 1.0))).isEqualTo(1.0);
        assertThat(speed(DriftController.decide(9_975, 10_000, 1.5))).isEqualTo(1.5);
    }

    @Test
    void aPlayerThatIsAheadIsSlowedAndOneThatIsBehindIsSpedUp() {
        assertThat(speed(DriftController.decide(10_060, 10_000, 1.0))).isLessThan(1.0).isGreaterThanOrEqualTo(0.95);
        assertThat(speed(DriftController.decide(9_940, 10_000, 1.0))).isGreaterThan(1.0).isLessThanOrEqualTo(1.05);
    }

    @Test
    void theChangeOfSpeedGrowsWithTheGapAndStopsAtFivePerCent() {
        double small = speed(DriftController.decide(10_040, 10_000, 1.0));
        double larger = speed(DriftController.decide(10_080, 10_000, 1.0));
        double huge = speed(DriftController.decide(10_900, 10_000, 1.0));
        double hugeBehind = speed(DriftController.decide(9_100, 10_000, 1.0));

        assertThat(larger).isLessThan(small);
        assertThat(huge).isEqualTo(0.95);
        assertThat(hugeBehind).isEqualTo(1.05);
    }

    @Test
    void theChangeIsAShareOfTheHostsSpeed() {
        assertThat(speed(DriftController.decide(10_900, 10_000, 2.0))).isEqualTo(1.9);
        assertThat(speed(DriftController.decide(9_100, 10_000, 0.5))).isEqualTo(0.525);
    }

    @Test
    void aGapOfMoreThanASecondEitherWayIsASeek() {
        assertThat(DriftController.decide(11_001, 10_000, 1.0)).isInstanceOf(Action.Seek.class);
        assertThat(DriftController.decide(8_999, 10_000, 1.0)).isInstanceOf(Action.Seek.class);
        assertThat(DriftController.decide(11_000, 10_000, 1.0)).isInstanceOf(Action.Speed.class);
        assertThat(DriftController.decide(9_000, 10_000, 1.0)).isInstanceOf(Action.Speed.class);
    }
}
