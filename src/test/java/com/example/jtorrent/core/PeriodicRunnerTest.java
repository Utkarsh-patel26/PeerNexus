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
    void sessionRoundsRunIndependentlyAndCancelInterruptsBlockedWork() throws Exception {
        var runner = PeriodicRunner.sessionTimers();
        var entered = new java.util.concurrent.CompletableFuture<Thread>();
        var release = new java.util.concurrent.CountDownLatch(1);
        var interrupted = new java.util.concurrent.CountDownLatch(1);
        Runnable cancel = runner.schedule(10, () -> {
            entered.complete(Thread.currentThread());
            try {
                release.await();
            } catch (InterruptedException expected) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
        });
        try {
            Thread worker = entered.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(worker.isVirtual()).isTrue();
            AtomicInteger rounds = new AtomicInteger();
            Runnable other = runner.schedule(10, rounds::incrementAndGet);
            try {
                await().atMost(Duration.ofSeconds(5)).until(() -> rounds.get() >= 2);
                cancel.run();
                assertThat(interrupted.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(worker.join(Duration.ofSeconds(5))).isTrue();
            } finally {
                other.run();
            }
        } finally {
            release.countDown();
            cancel.run();
        }
    }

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
