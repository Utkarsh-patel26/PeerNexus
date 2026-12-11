package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.core.TransferView;
import java.util.List;
import org.junit.jupiter.api.Test;

class TransferSummaryPresenterTest {

    private record Fake(long rate, long total, int peers) implements TransferView {
        @Override
        public long getUploadRateBytesPerSec() {
            return rate;
        }

        @Override
        public long getDownloadRateBytesPerSec() {
            return 0;
        }

        @Override
        public long getTotalUploadedBytes() {
            return total;
        }

        @Override
        public int getConnectedPeerCount() {
            return peers;
        }
    }

    @Test
    void summaryShowsRealSumOfSessionFigures() {
        var summary = TransferSummaryPresenter.summarize(
                List.of(new Fake(2_048, 10_000, 3), new Fake(1_024, 500, 2)));

        assertThat(summary.uploadRate()).isEqualTo(3_072);
        assertThat(summary.uploadedBytes()).isEqualTo(10_500);
        assertThat(summary.peers()).isEqualTo(5);
    }

    @Test
    void summaryOfNoSessionsIsZero() {
        var summary = TransferSummaryPresenter.summarize(List.of());

        assertThat(summary.uploadRate()).isZero();
        assertThat(summary.uploadedBytes()).isZero();
        assertThat(summary.peers()).isZero();
    }

    @Test
    void statusBarSpeedTextFollowsTheRate() {
        assertThat(TransferSummaryPresenter.formatSpeed(0)).isEqualTo("0 KB/s");
        assertThat(TransferSummaryPresenter.formatSpeed(512)).isEqualTo("512 B/s");
        assertThat(TransferSummaryPresenter.formatSpeed(1_536)).isEqualTo("1.5 KB/s");
        assertThat(TransferSummaryPresenter.formatSpeed(2L * 1024 * 1024)).isEqualTo("2.00 MB/s");
    }

    @Test
    void statisticsPanelUploadedTextFollowsTheTotal() {
        assertThat(TransferSummaryPresenter.formatBytes(0)).isEqualTo("0 B");
        assertThat(TransferSummaryPresenter.formatBytes(1_536)).isEqualTo("1.5 KB");
        assertThat(TransferSummaryPresenter.formatBytes(3L * 1024 * 1024)).isEqualTo("3.0 MB");
    }
}
