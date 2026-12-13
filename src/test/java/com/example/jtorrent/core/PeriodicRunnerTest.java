package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PeriodicRunnerTest {

    @Test
    void aTaskThatFailsOnceKeepsRunningOnSchedule() {
        AtomicInteger runs = new AtomicInteger();
        Runnable cancel = PeriodicRunner.system().schedule(20, () -> {
            if (runs.incrementAndGet() == 1) {
                throw new AssertionError("a bug in one round");
            }
        });
        try {
            await().atMost(Duration.ofSeconds(10)).until(() -> runs.get() >= 3);
        } finally {
            cancel.run();
        }
    }

    @Test
    void aCancelledTaskStopsRunning() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        Runnable cancel = PeriodicRunner.system().schedule(20, runs::incrementAndGet);
        await().atMost(Duration.ofSeconds(10)).until(() -> runs.get() >= 1);

        cancel.run();
        int after = runs.get();

        await().pollDelay(Duration.ofMillis(200)).atMost(Duration.ofSeconds(5)).until(() -> true);
        assertThat(runs.get()).isLessThanOrEqualTo(after + 1);
    }
}
