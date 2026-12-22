package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Which torrents run: the active download, seed and total limits, and the priority order of those waiting. */
class TorrentQueueManagerTest {

    private final AtomicInteger maxDownloads = new AtomicInteger(2);
    private final AtomicInteger maxSeeds = new AtomicInteger(5);
    private final AtomicInteger maxTotal = new AtomicInteger(0);
    private final AtomicLong clock = new AtomicLong(1_000_000);
    private final TorrentQueueManager queue = new TorrentQueueManager(maxDownloads::get, maxSeeds::get, maxTotal::get,
            clock::get);

    /** A torrent whose running and complete flags the test controls. */
    private static final class Fake implements TorrentQueueManager.Queueable {
        boolean running;
        boolean complete;
        int starts;
        int stops;

        @Override
        public boolean isRunning() {
            return running;
        }

        @Override
        public boolean isComplete() {
            return complete;
        }

        @Override
        public void start() {
            running = true;
            starts++;
        }

        @Override
        public void stop() {
            running = false;
            stops++;
        }
    }

    private Fake add(String hash, boolean complete) {
        Fake fake = new Fake();
        fake.complete = complete;
        queue.add(hash, fake);
        queue.request(hash);
        return fake;
    }

    @Test
    void withTwoActiveDownloadsAllowedAndFourRequestedExactlyTheFirstTwoRun() {
        Fake a = add("a", false);
        Fake b = add("b", false);
        Fake c = add("c", false);
        Fake d = add("d", false);

        assertThat(List.of(a.running, b.running, c.running, d.running)).containsExactly(true, true, false, false);
        assertThat(queue.isQueued("a")).isFalse();
        assertThat(queue.isQueued("c")).isTrue();
        assertThat(queue.isQueued("d")).isTrue();
    }

    @Test
    void whenARunningDownloadFinishesItsSlotGoesToTheNextByPriority() {
        Fake a = add("a", false);
        add("b", false);
        Fake c = add("c", false);
        Fake d = add("d", false);

        a.complete = true; // finished downloading: now a seed, which does not use a download slot
        queue.process();

        assertThat(c.running).isTrue();
        assertThat(d.running).isFalse();
        assertThat(a.running).as("the seed keeps running").isTrue();
        assertThat(queue.isQueued("d")).isTrue();
    }

    @Test
    void reorderingChangesWhichQueuedTorrentStartsNext() {
        Fake a = add("a", false);
        add("b", false);
        Fake c = add("c", false);
        Fake d = add("d", false);

        queue.moveToTop("d");
        assertThat(queue.order()).containsExactly("d", "a", "b", "c");
        a.running = false;
        a.complete = true;
        queue.release("a");

        assertThat(d.running).isTrue();
        assertThat(c.running).isFalse();
    }

    @Test
    void moveUpMoveDownAndMoveToBottomShiftOneTorrentAtATime() {
        add("a", false);
        add("b", false);
        add("c", false);

        queue.moveDown("a");
        assertThat(queue.order()).containsExactly("b", "a", "c");
        queue.moveUp("c");
        assertThat(queue.order()).containsExactly("b", "c", "a");
        queue.moveToBottom("b");
        assertThat(queue.order()).containsExactly("c", "a", "b");
        queue.moveUp("c");
        assertThat(queue.order()).as("the top one cannot move up").containsExactly("c", "a", "b");
        queue.moveDown("b");
        assertThat(queue.order()).as("the bottom one cannot move down").containsExactly("c", "a", "b");
    }

    @Test
    void seedsHaveTheirOwnLimitSoOnlyTheFirstOfThreeSeedsRunsWhenOneIsAllowed() {
        maxSeeds.set(1);
        Fake s1 = add("s1", true);
        Fake s2 = add("s2", true);
        Fake s3 = add("s3", true);
        Fake download = add("dl", false);

        assertThat(List.of(s1.running, s2.running, s3.running)).containsExactly(true, false, false);
        assertThat(download.running).as("downloads are not held up by seeds").isTrue();

        queue.release("s1");

        assertThat(s2.running).isTrue();
        assertThat(s3.running).isFalse();
    }

    @Test
    void theTotalLimitCoversDownloadsAndSeedsTogether() {
        maxTotal.set(3);
        Fake d1 = add("d1", false);
        Fake d2 = add("d2", false);
        Fake s1 = add("s1", true);
        Fake s2 = add("s2", true);

        assertThat(List.of(d1.running, d2.running, s1.running, s2.running)).containsExactly(true, true, true, false);
    }

    @Test
    void loweringALimitStopsTheLowestPriorityActiveTorrentsAndTheyWaitInTheQueue() {
        Fake a = add("a", false);
        Fake b = add("b", false);
        maxDownloads.set(1);

        queue.process();

        assertThat(a.running).isTrue();
        assertThat(b.running).isFalse();
        assertThat(queue.isQueued("b")).as("stopped by the queue, not by the user").isTrue();

        maxDownloads.set(2);
        queue.process();
        assertThat(b.running).isTrue();
    }

    @Test
    void aTorrentTheUserStoppedIsNotQueuedAndIsNeverRestartedByTheQueue() {
        Fake a = add("a", false);
        add("b", false);
        Fake c = add("c", false);

        queue.release("a");

        assertThat(a.running).isFalse();
        assertThat(queue.isQueued("a")).isFalse();
        assertThat(c.running).as("a's slot went to c").isTrue();
        queue.process();
        assertThat(a.starts).isEqualTo(1);
    }

    @Test
    void aTorrentThatStopsByItselfGivesUpItsSlotAfterTheStartupGraceAndIsNotRestarted() {
        Fake a = add("a", false);
        Fake b = add("b", false);
        Fake c = add("c", false);
        a.running = false; // it ended (for example seed after complete is off)

        queue.process();
        assertThat(c.running).as("still within the start-up grace").isFalse();

        clock.addAndGet(20_000);
        queue.process();

        assertThat(c.running).isTrue();
        assertThat(a.starts).isEqualTo(1);
        assertThat(queue.isQueued("a")).isFalse();
        assertThat(b.running).isTrue();
    }

    @Test
    void bulkPauseAndShutdownNeverStartWaitingTorrents() {
        Fake a = add("a", false);
        Fake b = add("b", false);
        Fake c = add("c", false);
        assertThat(queue.releaseAll()).isEqualTo(3);
        assertThat(queue.releaseAll()).isZero();
        assertThat(a.stops).isOne();
        assertThat(b.stops).isOne();
        assertThat(c.starts).isZero();
        assertThat(queue.isWanted("c")).isFalse();

        queue.request("b");
        queue.request("a");
        queue.request("c");
        queue.shutdown();
        assertThat(c.starts).isZero();
        assertThat(queue.order()).isEmpty();
    }

    @Test
    void aPendingStartMustStillOwnItsSlotAndRegistration() {
        add("first", false);
        Fake old = add("same", false);
        assertThat(queue.hasSlot("same", old)).isTrue();
        maxDownloads.set(1);
        queue.process();
        assertThat(queue.isWanted("same")).isTrue();
        assertThat(queue.hasSlot("same", old)).isFalse();
        queue.remove("same");
        queue.remove("first");
        Fake replacement = add("same", false);
        assertThat(queue.hasSlot("same", replacement)).isTrue();
        assertThat(queue.hasSlot("same", old)).isFalse();
    }

    @Test
    void trimPerClassBeforeTotalAndHonorPriorityAcrossClasses() {
        Fake a = add("a", false);
        Fake b = add("b", false);
        Fake c = add("c", true);
        Fake d = add("d", true);
        maxDownloads.set(1);
        maxTotal.set(3);
        queue.process();
        assertThat(b.stops).isOne();
        assertThat(d.stops).isZero();
        maxTotal.set(2);
        queue.process();
        assertThat(d.stops).isOne();
        assertThat(a.running && c.running).isTrue();
        maxTotal.set(0);
        queue.process();
        assertThat(d.running).isTrue();
        assertThat(b.running).isFalse();
    }

    @Test
    void removingATorrentFreesItsSlotAndForgetsIt() {
        Fake a = add("a", false);
        add("b", false);
        Fake c = add("c", false);

        queue.remove("a");

        assertThat(a.stops).isEqualTo(1);
        assertThat(queue.order()).containsExactly("b", "c");
        assertThat(c.running).isTrue();
    }
}
