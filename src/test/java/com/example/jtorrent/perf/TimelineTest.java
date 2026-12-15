package com.example.jtorrent.perf;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TimelineTest {

    private final Timeline timeline = Timeline.shared();

    @AfterEach
    void stop() {
        timeline.stop();
    }

    @Test
    void nothingIsRecordedUntilItIsStarted() {
        timeline.start();
        timeline.stop();
        timeline.mark("connect-try", "10.0.0.1:6881", 0);
        timeline.diskWrite(1_000, 2_000);

        assertThat(timeline.marks()).isEmpty();
        assertThat(timeline.diskSummary()).startsWith("writes=0");
    }

    @Test
    void marksComeBackInTheOrderTheyHappenedWithCountsAndFirstTimes() {
        timeline.start();
        timeline.mark("tracker-ask", "udp://t1", 0);
        timeline.mark("tracker-reply", "udp://t1", 50);
        timeline.mark("tracker-reply", "udp://t2", 7);

        assertThat(timeline.marks()).extracting(Timeline.Mark::kind)
                .containsExactly("tracker-ask", "tracker-reply", "tracker-reply");
        assertThat(timeline.count("tracker-reply")).isEqualTo(2);
        assertThat(timeline.firstAt("tracker-reply")).isGreaterThanOrEqualTo(0);
        assertThat(timeline.firstAt("dht-reply")).as("never happened").isEqualTo(-1);
    }

    @Test
    void startingAgainForgetsTheEarlierRun() {
        timeline.start();
        timeline.mark("piece", "0", 16384);
        timeline.diskWrite(0, 5_000);
        timeline.start();

        assertThat(timeline.marks()).isEmpty();
        assertThat(timeline.diskSummary()).startsWith("writes=0");
    }

    @Test
    void diskWritesAreSummedWithTheLongestAndTheTimeSpentWaitingForTheLock() {
        timeline.start();
        timeline.diskWrite(2_000_000, 100_000);
        timeline.diskWrite(3_000_000, 300_000);

        assertThat(timeline.diskSummary()).isEqualTo("writes=2 mean_us=200.0 max_us=300.0 lock_wait_ms=5");
    }
}
