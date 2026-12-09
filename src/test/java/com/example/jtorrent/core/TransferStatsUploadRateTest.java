package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.logging.Logger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class TransferStatsUploadRateTest {

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final TransferStats stats =
            new TransferStats(Mockito.mock(Logger.class), "test", now::get);

    @Test
    void uploadRateAndTotalStayExactlyZeroWithoutUploadActivity() {
        for (int tick = 0; tick < 200; tick++) {
            now.addAndGet(1_000);
            assertThat(stats.getUploadRateBytesPerSec()).isZero();
            assertThat(stats.getUploadedBytes()).isZero();
        }
    }

    @Test
    void uploadRateEqualsBytesDividedByWindowSeconds() {
        stats.recordUpload(10_000);
        stats.recordUpload(5_000);

        long windowSeconds = TransferStats.RATE_WINDOW_MS / 1000;
        assertThat(stats.getUploadRateBytesPerSec()).isEqualTo(15_000 / windowSeconds);
        assertThat(stats.getUploadedBytes()).isEqualTo(15_000);
    }

    @Test
    void uploadRateDropsToZeroOnceWindowHasPassedButTotalIsKept() {
        stats.recordUpload(8_000);
        now.addAndGet(TransferStats.RATE_WINDOW_MS + 1);

        assertThat(stats.getUploadRateBytesPerSec()).isZero();
        assertThat(stats.getUploadedBytes()).isEqualTo(8_000);
    }

    @Test
    void onlyBytesInsideTheWindowCountTowardsTheRate() {
        stats.recordUpload(50_000);
        now.addAndGet(TransferStats.RATE_WINDOW_MS - 1_000);
        stats.recordUpload(5_000);
        now.addAndGet(2_000);

        long windowSeconds = TransferStats.RATE_WINDOW_MS / 1000;
        assertThat(stats.getUploadRateBytesPerSec()).isEqualTo(5_000 / windowSeconds);
    }
}
