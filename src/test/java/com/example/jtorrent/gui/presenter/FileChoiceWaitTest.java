package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class FileChoiceWaitTest {

    private final AtomicLong now = new AtomicLong();

    private boolean await(long grace, java.util.function.LongPredicate awaitingAt, java.util.function.LongPredicate runningAt)
            throws Exception {
        return FileChoiceWait.await(() -> awaitingAt.test(now.get()), () -> runningAt.test(now.get()), now::get,
                millis -> now.addAndGet(millis), grace);
    }

    @Test
    void aSessionThatIsNotRunningYetIsWaitedFor() throws Exception {
        // running from 3 s, asks for the choice from 5 s: the first looks see a session that has not started
        assertThat(await(30_000, t -> t >= 5_000, t -> t >= 3_000)).isTrue();
    }

    @Test
    void aSessionThatNeverStartsIsGivenUpOnAfterTheGrace() throws Exception {
        assertThat(await(30_000, t -> false, t -> false)).isFalse();
        assertThat(now.get()).as("it waited about the grace, not forever").isBetween(30_000L, 31_000L);
    }

    @Test
    void aSessionThatRanAndThenStoppedWithoutAskingIsGivenUpOnAtOnce() throws Exception {
        assertThat(await(30_000, t -> false, t -> t < 2_000)).isFalse();
        assertThat(now.get()).isLessThan(3_000L);
    }

    @Test
    void aSessionThatAlreadyAsksIsReportedWithoutWaiting() throws Exception {
        assertThat(await(30_000, t -> true, t -> true)).isTrue();
        assertThat(now.get()).isZero();
    }
}
