package com.example.jtorrent.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.logging.Logger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class TransferStatsDownloadRateTest {

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final TransferStats stats =
            new TransferStats(Mockito.mock(Logger.class), "test", now::get);

    @Test
    void downloadRateIsBytesReceivedOverTheWindow() {
        stats.recordDownload(10_000);
        stats.recordDownload(10_000);

        assertThat(stats.getDownloadRateBytesPerSec()).isEqualTo(20_000 / 5);
        assertThat(stats.getUploadRateBytesPerSec()).isZero();
    }

    @Test
    void downloadRateDecaysToZeroAfterTheWindow() {
        stats.recordDownload(10_000);
        now.addAndGet(TransferStats.RATE_WINDOW_MS + 1);

        assertThat(stats.getDownloadRateBytesPerSec()).isZero();
        assertThat(stats.getDownloadedBytes()).isEqualTo(10_000);
    }
}
