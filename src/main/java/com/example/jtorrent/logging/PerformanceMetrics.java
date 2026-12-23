package com.example.jtorrent.logging;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Performance metrics collection and periodic logging.
 * Phase 1.4.1: Logging & Diagnostics
 */
public final class PerformanceMetrics implements AutoCloseable {

    private static final Logger logger = Logger.getLogger(PerformanceMetrics.class);

    private final Map<String, LongAdder> counters = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> gauges = new ConcurrentHashMap<>();
    private final Map<String, Histogram> histograms = new ConcurrentHashMap<>();

    private final ScheduledExecutorService scheduler;
    private final long logIntervalSeconds;
    private final Runnable onPeriodicLog;

    /**
     * Create a performance metrics collector.
     *
     * @param logIntervalSeconds interval between periodic log outputs (0 to
     *                           disable)
     */
    public PerformanceMetrics(long logIntervalSeconds) {
        this(logIntervalSeconds, () -> { });
    }

    /**
     * Create a collector that additionally invokes a hook after each periodic log.
     *
     * @param logIntervalSeconds interval between periodic log outputs (0 to disable)
     * @param onPeriodicLog      invoked after every periodic log run
     */
    PerformanceMetrics(long logIntervalSeconds, Runnable onPeriodicLog) {
        this.logIntervalSeconds = logIntervalSeconds;
        this.onPeriodicLog = onPeriodicLog;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "PerformanceMetrics-Logger");
            t.setDaemon(true);
            return t;
        });

        if (logIntervalSeconds > 0) {
            scheduler.scheduleAtFixedRate(
                    () -> {
                        logMetrics();
                        this.onPeriodicLog.run();
                    },
                    logIntervalSeconds,
                    logIntervalSeconds,
                    TimeUnit.SECONDS);
        }
    }

    /**
     * Create a performance metrics collector with 60-second logging interval.
     */
    private static final PerformanceMetrics SHARED = new PerformanceMetrics(0);

    /**
     * The metrics of this process, fed by the sessions, disk, tracker and DHT code.
     *
     * @return the shared instance
     */
    public static PerformanceMetrics shared() {
        return SHARED;
    }

    /**
     * Everything as a JSON-ready map: counters, gauges and histograms.
     *
     * @return map
     */
    public java.util.Map<String, Object> toMap() {
        java.util.Map<String, Object> counterMap = new java.util.TreeMap<>();
        counters.forEach((name, value) -> counterMap.put(name, value.sum()));
        java.util.Map<String, Object> gaugeMap = new java.util.TreeMap<>();
        gauges.forEach((name, value) -> gaugeMap.put(name, value.get()));
        java.util.Map<String, Object> histogramMap = new java.util.TreeMap<>();
        histograms.forEach((name, h) -> {
            java.util.Map<String, Object> summary = new java.util.LinkedHashMap<>();
            summary.put("count", h.getCount());
            summary.put("min", h.getMin());
            summary.put("max", h.getMax());
            summary.put("avg", h.getAverage());
            summary.put("p50", h.getPercentile(50));
            summary.put("p99", h.getPercentile(99));
            histogramMap.put(name, summary);
        });
        java.util.Map<String, Object> all = new java.util.LinkedHashMap<>();
        all.put("counters", counterMap);
        all.put("gauges", gaugeMap);
        all.put("histograms", histogramMap);
        return all;
    }

    /**
     * Everything in the Prometheus text exposition format.
     *
     * @return text
     */
    public String toPrometheus() {
        StringBuilder out = new StringBuilder();
        new java.util.TreeMap<>(counters).forEach((name, value) -> {
            String metric = "peernexus_" + promName(name) + "_total";
            out.append("# TYPE ").append(metric).append(" counter\n").append(metric).append(' ')
                .append(value.sum()).append('\n');
        });
        new java.util.TreeMap<>(gauges).forEach((name, value) -> {
            String metric = "peernexus_" + promName(name);
            out.append("# TYPE ").append(metric).append(" gauge\n").append(metric).append(' ')
                .append(value.get()).append('\n');
        });
        new java.util.TreeMap<>(histograms).forEach((name, h) -> {
            String metric = "peernexus_" + promName(name);
            out.append("# TYPE ").append(metric).append(" summary\n");
            out.append(metric).append("{quantile=\"0.5\"} ").append(h.getPercentile(50)).append('\n');
            out.append(metric).append("{quantile=\"0.99\"} ").append(h.getPercentile(99)).append('\n');
            out.append(metric).append("_sum ").append(Math.round(h.getAverage() * h.getCount())).append('\n');
            out.append(metric).append("_count ").append(h.getCount()).append('\n');
        });
        return out.toString();
    }

    private static String promName(String name) {
        return name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "_");
    }

    public PerformanceMetrics() {
        this(60);
    }

    /**
     * Increment a counter.
     *
     * @param name counter name
     */
    public void incrementCounter(String name) {
        incrementCounter(name, 1);
    }

    /**
     * Increment a counter by a specific amount.
     *
     * @param name   counter name
     * @param amount amount to add
     */
    public void incrementCounter(String name, long amount) {
        LongAdder counter = counters.get(name); // called for every block: the lookup alone takes no lock
        (counter != null ? counter : counters.computeIfAbsent(name, k -> new LongAdder())).add(amount);
    }

    /**
     * Set a gauge value.
     *
     * @param name  gauge name
     * @param value gauge value
     */
    public void setGauge(String name, long value) {
        gauges.computeIfAbsent(name, k -> new AtomicLong()).set(value);
    }

    /**
     * Update gauge by adding to current value.
     *
     * @param name  gauge name
     * @param delta delta to add (can be negative)
     */
    public void updateGauge(String name, long delta) {
        gauges.computeIfAbsent(name, k -> new AtomicLong()).addAndGet(delta);
    }

    /**
     * Record a duration in a histogram.
     *
     * @param name       histogram name
     * @param durationMs duration in milliseconds
     */
    public void recordDuration(String name, long durationMs) {
        histograms.computeIfAbsent(name, k -> new Histogram()).record(durationMs);
    }

    /**
     * Get counter value.
     *
     * @param name counter name
     * @return counter value or 0
     */
    public long getCounter(String name) {
        LongAdder counter = counters.get(name);
        return counter != null ? counter.sum() : 0;
    }

    /**
     * Get gauge value.
     *
     * @param name gauge name
     * @return gauge value or 0
     */
    public long getGauge(String name) {
        AtomicLong gauge = gauges.get(name);
        return gauge != null ? gauge.get() : 0;
    }

    /**
     * Get histogram statistics.
     *
     * @param name histogram name
     * @return histogram or null
     */
    public Histogram getHistogram(String name) {
        return histograms.get(name);
    }

    /**
     * Log all metrics.
     */
    public void logMetrics() {
        StringBuilder sb = new StringBuilder();
        sb.append("Performance Metrics:");

        // Log counters
        if (!counters.isEmpty()) {
            sb.append("\n  Counters:");
            counters.forEach((name, value) -> sb.append("\n    ").append(name).append(": ").append(value.sum()));
        }

        // Log gauges
        if (!gauges.isEmpty()) {
            sb.append("\n  Gauges:");
            gauges.forEach((name, value) -> sb.append("\n    ").append(name).append(": ").append(value.get()));
        }

        // Log histograms
        if (!histograms.isEmpty()) {
            sb.append("\n  Histograms:");
            histograms.forEach((name, histogram) -> {
                sb.append("\n    ").append(name).append(": ");
                sb.append("count=").append(histogram.getCount());
                sb.append(", min=").append(histogram.getMin());
                sb.append(", max=").append(histogram.getMax());
                sb.append(", avg=").append(String.format("%.2f", histogram.getAverage()));
                sb.append(", p50=").append(histogram.getPercentile(50));
                sb.append(", p99=").append(histogram.getPercentile(99));
            });
        }

        logger.info(sb.toString());
    }

    /**
     * Reset all metrics.
     */
    public void reset() {
        counters.clear();
        gauges.clear();
        histograms.clear();
    }

    /**
     * Configured periodic logging interval in seconds (0 when disabled).
     *
     * @return interval seconds
     */
    public long getLogIntervalSeconds() {
        return logIntervalSeconds;
    }

    /**
     * Whether the periodic logger has been shut down.
     *
     * @return true after close
     */
    public boolean isClosed() {
        return scheduler.isShutdown();
    }

    @Override
    public void close() {
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Simple histogram for tracking distributions.
     */
    public static class Histogram {
        private final LongAdder count = new LongAdder();
        private final LongAdder sum = new LongAdder();
        private final AtomicLong min = new AtomicLong(Long.MAX_VALUE);
        private final AtomicLong max = new AtomicLong(Long.MIN_VALUE);
        private final long[] buckets = new long[100]; // For percentile calculation
        private final Object bucketLock = new Object();

        /**
         * Record a value.
         *
         * @param value value to record
         */
        public void record(long value) {
            count.increment();
            sum.add(value);

            // Update min
            long currentMin;
            do {
                currentMin = min.get();
                if (value >= currentMin) {
                    break;
                }
            } while (!min.compareAndSet(currentMin, value));

            // Update max
            long currentMax;
            do {
                currentMax = max.get();
                if (value <= currentMax) {
                    break;
                }
            } while (!max.compareAndSet(currentMax, value));

            // Update bucket for percentile (values 0-99 go into respective buckets, >=100
            // go into last)
            int bucket = (int) Math.min(value, buckets.length - 1);
            synchronized (bucketLock) {
                buckets[bucket]++;
            }
        }

        public long getCount() {
            return count.sum();
        }

        public long getMin() {
            long v = min.get();
            return v == Long.MAX_VALUE ? 0 : v;
        }

        public long getMax() {
            long v = max.get();
            return v == Long.MIN_VALUE ? 0 : v;
        }

        public double getAverage() {
            long c = count.sum();
            return c > 0 ? (double) sum.sum() / c : 0.0;
        }

        /**
         * Get percentile value.
         *
         * @param percentile percentile (0-100)
         * @return approximate percentile value
         */
        public long getPercentile(int percentile) {
            if (percentile < 0 || percentile > 100) {
                throw new IllegalArgumentException("Percentile must be 0-100");
            }

            long totalCount = count.sum();
            if (totalCount == 0) {
                return 0;
            }

            long targetCount = (long) (totalCount * percentile / 100.0);
            long cumulative = 0;

            synchronized (bucketLock) {
                for (int i = 0; i < buckets.length; i++) {
                    cumulative += buckets[i];
                    if (cumulative >= targetCount) {
                        return i;
                    }
                }
            }

            return buckets.length - 1;
        }
    }

    // ========================================
    // Predefined metric names for consistency
    // ========================================

    public static final String PIECES_DOWNLOADED = "pieces.downloaded";
    public static final String PIECES_VERIFIED = "pieces.verified";
    public static final String PIECES_FAILED = "pieces.failed";
    public static final String BYTES_DOWNLOADED = "bytes.downloaded";
    public static final String BYTES_UPLOADED = "bytes.uploaded";
    public static final String PEERS_CONNECTED = "peers.connected";
    public static final String PEERS_DISCONNECTED = "peers.disconnected";
    public static final String TRACKER_ANNOUNCES = "tracker.announces";
    public static final String DHT_QUERIES = "dht.queries";
    public static final String DISK_READS = "disk.reads";
    public static final String DISK_WRITES = "disk.writes";
    public static final String TRACKER_RESPONSE_TIME_MS = "tracker.response.time.ms";

    // Gauges
    public static final String ACTIVE_PEERS = "active.peers";
    public static final String ACTIVE_TORRENTS = "active.torrents";
    public static final String DOWNLOAD_RATE_BPS = "download.rate.bps";
    public static final String UPLOAD_RATE_BPS = "upload.rate.bps";
    public static final String PENDING_REQUESTS = "pending.requests";
}
