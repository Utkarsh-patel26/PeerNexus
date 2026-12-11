package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.jtorrent.core.TransferView;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The history the speed graph draws: real rates in, KB/s samples, current, average and peak out. */
class SpeedHistoryTest {

    private static final long KB = 1024;

    @Test
    void samplesAreConvertedToKilobytesPerSecondInArrivalOrder() {
        SpeedHistory history = new SpeedHistory(60);

        history.add(2 * KB, 512);
        history.add(4 * KB, 1024);

        assertThat(history.downloadKBps()).containsExactly(2.0, 4.0);
        assertThat(history.uploadKBps()).containsExactly(0.5, 1.0);
        assertThat(history.currentDownloadKBps()).isEqualTo(4.0);
        assertThat(history.currentUploadKBps()).isEqualTo(1.0);
    }

    @Test
    void averageAndPeakCoverTheSamplesAndThePeakSurvivesTheWindow() {
        SpeedHistory history = new SpeedHistory(3);
        history.add(10 * KB, 0);
        history.add(2 * KB, 0);
        history.add(4 * KB, 0);
        history.add(6 * KB, 0);

        assertThat(history.downloadKBps()).as("only the last three seconds are kept").containsExactly(2.0, 4.0, 6.0);
        assertThat(history.averageDownloadKBps()).isEqualTo(4.0);
        assertThat(history.peakDownloadKBps()).as("the peak is the highest ever seen").isEqualTo(10.0);

        history.resetPeaks();
        assertThat(history.peakDownloadKBps()).isZero();
    }

    @Test
    void shorteningTheWindowDropsOldSamplesAndLengtheningKeepsMore() {
        SpeedHistory history = new SpeedHistory(5);
        for (int i = 1; i <= 5; i++) {
            history.add(i * KB, 0);
        }

        history.setWindowSeconds(2);
        assertThat(history.downloadKBps()).containsExactly(4.0, 5.0);

        history.setWindowSeconds(10);
        history.add(6 * KB, 0);
        assertThat(history.downloadKBps()).containsExactly(4.0, 5.0, 6.0);
    }

    @Test
    void anEmptyHistoryReadsZeroAndClearForgetsEverything() {
        SpeedHistory history = new SpeedHistory(10);

        assertThat(history.averageDownloadKBps()).isZero();
        assertThat(history.currentUploadKBps()).isZero();
        history.add(9 * KB, 9 * KB);
        history.clear();

        assertThat(history.downloadKBps()).isEmpty();
        assertThat(history.peakUploadKBps()).isZero();
    }

    @Test
    void totalsAddTheRatesOfEveryTorrent() {
        TransferView a = mock(TransferView.class);
        TransferView b = mock(TransferView.class);
        when(a.getDownloadRateBytesPerSec()).thenReturn(100L);
        when(b.getDownloadRateBytesPerSec()).thenReturn(250L);
        when(a.getUploadRateBytesPerSec()).thenReturn(7L);
        when(b.getUploadRateBytesPerSec()).thenReturn(0L);

        assertThat(SpeedHistory.totalDownload(List.of(a, b))).isEqualTo(350L);
        assertThat(SpeedHistory.totalUpload(List.of(a, b))).isEqualTo(7L);
        assertThat(SpeedHistory.totalDownload(List.of())).isZero();
    }
}
