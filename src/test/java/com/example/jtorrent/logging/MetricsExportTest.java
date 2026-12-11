package com.example.jtorrent.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** What /api/metrics returns: JSON by default, Prometheus text on request. */
class MetricsExportTest {

    private PerformanceMetrics sample() {
        PerformanceMetrics metrics = new PerformanceMetrics(0);
        metrics.incrementCounter(PerformanceMetrics.BYTES_DOWNLOADED, 4096);
        metrics.incrementCounter(PerformanceMetrics.PIECES_VERIFIED, 3);
        metrics.setGauge(PerformanceMetrics.ACTIVE_PEERS, 7);
        for (long ms : new long[] {10, 20, 30, 40}) {
            metrics.recordDuration(PerformanceMetrics.TRACKER_RESPONSE_TIME_MS, ms);
        }
        return metrics;
    }

    @Test
    @SuppressWarnings("unchecked")
    void theMapHasCountersGaugesAndHistogramSummaries() {
        try (PerformanceMetrics metrics = sample()) {
            Map<String, Object> map = metrics.toMap();

            assertThat((Map<String, Object>) map.get("counters")).containsEntry("bytes.downloaded", 4096L)
                    .containsEntry("pieces.verified", 3L);
            assertThat((Map<String, Object>) map.get("gauges")).containsEntry("active.peers", 7L);
            Map<String, Object> histogram = (Map<String, Object>) ((Map<String, Object>) map.get("histograms"))
                    .get("tracker.response.time.ms");
            assertThat(histogram).containsEntry("count", 4L).containsEntry("min", 10L).containsEntry("max", 40L);
            assertThat(histogram).containsKeys("avg", "p50", "p99");
        }
    }

    @Test
    void prometheusTextHasTypedSamplesWithLegalNames() {
        try (PerformanceMetrics metrics = sample()) {
            String text = metrics.toPrometheus();

            assertThat(text).contains("# TYPE peernexus_bytes_downloaded_total counter")
                    .contains("peernexus_bytes_downloaded_total 4096")
                    .contains("# TYPE peernexus_active_peers gauge")
                    .contains("peernexus_active_peers 7")
                    .contains("# TYPE peernexus_tracker_response_time_ms summary")
                    .contains("peernexus_tracker_response_time_ms_count 4")
                    .contains("peernexus_tracker_response_time_ms{quantile=\"0.5\"}");
            assertThat(text.lines().filter(l -> !l.startsWith("#") && !l.isBlank()))
                    .allMatch(l -> l.split(" ")[0].matches("[a-z_]+([{]quantile=.*[}])?") && !l.split("[{ ]")[0].contains("."));
        }
    }

    @Test
    void anEmptyRegistryExportsEmptySections() {
        try (PerformanceMetrics metrics = new PerformanceMetrics(0)) {
            assertThat(metrics.toMap()).containsKeys("counters", "gauges", "histograms");
            assertThat(metrics.toPrometheus()).isBlank();
        }
    }
}
