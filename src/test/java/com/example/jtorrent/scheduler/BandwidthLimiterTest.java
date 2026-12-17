package com.example.jtorrent.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongBinaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The one token-bucket limiter, driven by a simulated clock: no real time passes in these tests. */
@Timeout(20)
class BandwidthLimiterTest {

    private static final long KB = 1024;
    private static final long STEP_MS = 10;
    /** Stops a broken limiter that grants everything from looping forever. */
    private static final long RUNAWAY = 64 * KB * 1000;

    private final AtomicLong now = new AtomicLong(5_000_000);
    private BandwidthLimiter limiter;

    @BeforeEach
    void setUp() {
        limiter = new BandwidthLimiter(0, 0, now::get, millis -> now.addAndGet(millis));
    }

    /** Bytes granted by hammering the limiter every 10 ms of simulated time for the given seconds. */
    private long drain(LongBinaryOperator request, int millis) {
        long total = 0;
        for (long elapsed = 0; elapsed < millis; elapsed += STEP_MS) {
            long granted;
            do {
                granted = request.applyAsLong(1, 64 * KB);
                total += granted;
            } while (granted > 0 && total < RUNAWAY);
            now.addAndGet(STEP_MS);
        }
        return total;
    }

    private long download(long scope, long bytes) {
        return limiter.requestDownload("t", bytes);
    }

    private long upload(long scope, long bytes) {
        return limiter.requestUpload("t", bytes);
    }

    @Test
    void aDownloadCapOf100KBpsGrantsAbout1000KBOverTenSimulatedSeconds() {
        limiter.setGlobalDownloadLimit(100 * KB);

        long bytes = drain(this::download, 10_000);

        assertThat(bytes).isBetween((long) (1000 * KB * 0.95), (long) (1000 * KB * 1.05));
    }

    @Test
    void anUploadCapOf100KBpsGrantsAbout1000KBOverTenSimulatedSeconds() {
        limiter.setGlobalUploadLimit(100 * KB);

        long bytes = drain(this::upload, 10_000);

        assertThat(bytes).isBetween((long) (1000 * KB * 0.95), (long) (1000 * KB * 1.05));
    }

    @Test
    void uploadAndDownloadCapsAreIndependent() {
        limiter.setGlobalUploadLimit(100 * KB);

        long downloaded = 0;
        for (int step = 0; step < 200; step++) {
            downloaded += limiter.requestDownload("t", 64 * KB);
            now.addAndGet(STEP_MS);
        }
        assertThat(downloaded).as("download is uncapped").isEqualTo(64 * KB * 200);
        assertThat(drain(this::upload, 2_000)).as("upload is capped").isLessThan(300 * KB);
    }

    @Test
    void zeroMeansUncapped() {
        assertThat(limiter.requestDownload("t", 10_000_000)).isEqualTo(10_000_000);
        assertThat(limiter.requestUpload("t", 10_000_000)).isEqualTo(10_000_000);
        limiter.setGlobalDownloadLimit(100 * KB);
        limiter.setGlobalDownloadLimit(0);
        assertThat(limiter.requestDownload("t", 10_000_000)).as("cap removed again").isEqualTo(10_000_000);
        assertThat(limiter.getGlobalDownloadLimit()).isZero();
    }

    @Test
    void aRuntimeChangeTakesEffectWithinOneRefillInterval() {
        limiter.setGlobalDownloadLimit(100 * KB);
        drain(this::download, 1_000);

        limiter.setGlobalDownloadLimit(10 * KB);
        now.addAndGet(BandwidthLimiter.REFILL_INTERVAL_MS);
        long firstInterval = limiter.requestDownload("t", 64 * KB);

        assertThat(firstInterval).as("one interval after lowering the cap, at most one interval's worth + burst")
                .isLessThanOrEqualTo(10 * KB / 10 * 2);
        assertThat(drain(this::download, 5_000)).as("then it runs at the new rate")
                .isBetween((long) (50 * KB * 0.9), (long) (50 * KB * 1.1) + 2 * KB);

        limiter.setGlobalDownloadLimit(200 * KB);
        now.addAndGet(BandwidthLimiter.REFILL_INTERVAL_MS);
        assertThat(limiter.requestDownload("t", 64 * KB)).as("raised cap is available after one interval")
                .isGreaterThan(10 * KB);
    }

    @Test
    void aPerTorrentCapLimitsThatTorrentOnlyAndTheGlobalCapLimitsAll() {
        limiter.setTorrentLimits("slow", 0, 10 * KB);
        limiter.setGlobalDownloadLimit(100 * KB);

        long slow = 0;
        long fast = 0;
        for (long elapsed = 0; elapsed < 10_000; elapsed += STEP_MS) {
            slow += drainOnce("slow");
            fast += drainOnce("fast");
            now.addAndGet(STEP_MS);
        }

        assertThat(slow).as("per-torrent cap").isBetween((long) (100 * KB * 0.9), (long) (100 * KB * 1.1) + 2 * KB);
        assertThat(slow + fast).as("global cap across torrents")
                .isBetween((long) (1000 * KB * 0.95), (long) (1000 * KB * 1.05));
    }

    private long drainOnce(String torrent) {
        long total = 0;
        long granted;
        do {
            granted = limiter.requestDownload(torrent, 64 * KB);
            total += granted;
        } while (granted > 0 && total < RUNAWAY);
        return total;
    }

    @Test
    void bytesTakenFromATorrentBucketAreGivenBackWhenTheGlobalCapGrantsLess() {
        limiter.setTorrentLimits("t", 0, 100 * KB);
        limiter.setGlobalDownloadLimit(10 * KB);

        long first = limiter.requestDownload("t", 64 * KB);
        now.addAndGet(1_000);
        long sinceGlobalRefill = limiter.requestDownload("other", 0);

        assertThat(first).isLessThanOrEqualTo(10 * KB);
        assertThat(sinceGlobalRefill).isZero();
        // the torrent bucket still has what the global cap did not allow through
        limiter.setGlobalDownloadLimit(0);
        assertThat(limiter.requestDownload("t", 64 * KB)).isGreaterThan(first);
    }

    @Test
    void removingATorrentRemovesItsCap() {
        limiter.setTorrentLimits("t", 0, 1 * KB);
        limiter.removeTorrent("t");

        assertThat(limiter.requestDownload("t", 1_000_000)).isEqualTo(1_000_000);
    }

    @Test
    void acquireWaitsOnTheInjectedSleeperUntilBytesAreAvailable() throws Exception {
        limiter.setGlobalDownloadLimit(100 * KB);
        long start = now.get();
        long total = 0;
        while (total < 500 * KB) {
            total += limiter.acquireDownload("t", Math.min(16 * KB, 500 * KB - total));
        }

        long simulatedMillis = now.get() - start;
        assertThat(simulatedMillis).as("500 KB at 100 KB/s takes about 5 simulated seconds")
                .isBetween(4_500L, 5_100L);
    }

    @Test
    void acquireOnAnUncappedLimiterDoesNotWait() throws Exception {
        long start = now.get();

        assertThat(limiter.acquireUpload("t", 1_000_000)).isEqualTo(1_000_000);

        assertThat(now.get()).isEqualTo(start);
    }

    @Test
    void concurrentRequestsNeverGrantMoreThanTheBucketHolds() throws Exception {
        limiter.setGlobalDownloadLimit(100 * KB);
        java.util.concurrent.atomic.AtomicLong granted = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
            for (int t = 0; t < 8; t++) {
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 2_000; i++) {
                        granted.addAndGet(limiter.requestDownload("t", 1_000));
                    }
                }));
            }
            for (java.util.concurrent.Future<?> future : futures) {
                future.get(10, java.util.concurrent.TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(granted.get()).as("the clock never moved, so at most one bucket (100 ms of the rate) was granted")
                .isBetween(1L, 100 * KB / 10);
    }

    @Test
    void aLimitOfZeroAfterALimitReleasesEverythingImmediately() {
        limiter.setGlobalUploadLimit(1 * KB);
        drain(this::upload, 100);

        limiter.setGlobalUploadLimit(0);

        assertThat(limiter.requestUpload("t", 5_000_000)).isEqualTo(5_000_000);
    }
}
