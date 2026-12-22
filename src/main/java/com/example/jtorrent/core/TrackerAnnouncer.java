package com.example.jtorrent.core;

import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.TrackerResponseEvent;
import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.tracker.AnnounceRequest;
import com.example.jtorrent.tracker.AnnounceResponse;
import com.example.jtorrent.tracker.PeerEndpoint;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Decides when and with which event a torrent announces to each tracker (BEP 3 / BEP 15):
 * {@code started} on the first successful announce, no event on regular re-announces,
 * {@code completed} once, {@code stopped} on shutdown, honouring {@code interval} and
 * {@code min interval}.
 */
public final class TrackerAnnouncer {

    /** Sends one announce to a tracker. */
    public interface Transport {
        AnnounceResponse announce(String trackerUrl, AnnounceRequest request) throws Exception;
    }

    /** Lowest spacing between two announces to one tracker when peers are wanted. */
    public static final int MIN_RETRY_SECONDS = 30;

    /** Interval assumed when a tracker does not report one. */
    public static final int DEFAULT_INTERVAL_SECONDS = 1800;

    /** Transfer figures sent with every announce. */
    public record Totals(long uploaded, long downloaded, long left) {
    }

    /** Outcome of {@link #announce}. */
    public record Result(boolean announced, List<PeerEndpoint> peers, int seeders, int leechers) {
    }

    private static final Logger LOGGER = Logger.getLogger(TrackerAnnouncer.class);

    /** Per-tracker bookkeeping; the UI reads the last published snapshot even during a slow response. */
    private static final class State {
        final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        volatile TrackerStatus snapshot;
        boolean started;
        boolean completedSent;
        boolean stoppedSent;
        long lastAttemptMs = -1;
        long intervalSeconds = DEFAULT_INTERVAL_SECONDS;
        long minIntervalSeconds;
        TrackerStatus.State status = TrackerStatus.State.NOT_CONTACTED;
        int seeders;
        int leechers;
        int peers;
        int announces;
        String message = "";
    }

    private final byte[] infoHash;
    private final byte[] peerId;
    private final IntSupplier port;
    private final Supplier<Totals> totals;
    private final LongSupplier clock;
    private final Transport transport;
    private final Map<String, State> states = new ConcurrentHashMap<>();

    public TrackerAnnouncer(byte[] infoHash, byte[] peerId, IntSupplier port, Supplier<Totals> totals,
            LongSupplier clock, Transport transport) {
        this.infoHash = infoHash.clone();
        this.peerId = peerId.clone();
        this.port = port;
        this.totals = totals;
        this.clock = clock;
        this.transport = transport;
    }

    /** Show only the origin in diagnostics. Private trackers may embed credentials anywhere in the path. */
    static String diagnosticOrigin(String url) {
        try {
            java.net.URI uri = java.net.URI.create(url);
            String scheme = uri.getScheme();
            if (uri.getHost() != null && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                    || "udp".equalsIgnoreCase(scheme))) {
                return scheme + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
            }
        } catch (IllegalArgumentException ignored) {
            // URI exception messages also contain the input.
        }
        return "invalid tracker";
    }

    /**
     * Transport that talks to real HTTP(S) and UDP trackers.
     *
     * @return transport
     */
    public static Transport defaultTransport() {
        return (url, request) -> {
            try (var client = com.example.jtorrent.tracker.TrackerClient.create(java.net.URI.create(url))) {
                return client.announce(request);
            }
        };
    }

    /**
     * Announce to a tracker if one is due.
     *
     * @param trackerUrl tracker announce URL
     * @param needPeers  true when more peers are wanted (allows announcing earlier than
     *                   {@code interval}, but never before {@code min interval})
     * @param force      announce regardless of timing (user-requested re-announce)
     * @return result; {@code announced} is false when nothing was due
     * @throws Exception if the tracker cannot be reached
     */
    public Result announce(String trackerUrl, boolean needPeers, boolean force) throws Exception {
        State state = states.computeIfAbsent(trackerUrl, u -> new State());
        state.lock.lockInterruptibly();
        try {
            long now = clock.getAsLong();
            if (!force && !isDue(state, needPeers, now)) {
                return new Result(false, List.of(), 0, 0);
            }
            AnnounceRequest.Event event = state.started
                    ? AnnounceRequest.Event.NONE : AnnounceRequest.Event.STARTED;
            state.lastAttemptMs = now;
            state.announces++;
            PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.TRACKER_ANNOUNCES);
            AnnounceResponse response;
            try {
                response = transport.announce(trackerUrl, request(event));
                PerformanceMetrics.shared().recordDuration(PerformanceMetrics.TRACKER_RESPONSE_TIME_MS, clock.getAsLong() - now);
            } catch (Exception e) {
                state.status = TrackerStatus.State.FAILED;
                state.message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                EventBus.getInstance().publish(new TrackerResponseEvent(infoHash, trackerUrl, false, 0, state.message));
                throw e;
            }
            if (response == null || response.isFailure()) {
                LOGGER.warn("Tracker %s rejected announce", diagnosticOrigin(trackerUrl));
                state.status = TrackerStatus.State.FAILED;
                state.message = response == null ? "No answer" : response.failureReason();
                EventBus.getInstance().publish(new TrackerResponseEvent(infoHash, trackerUrl, false, 0, state.message));
                return new Result(true, List.of(), 0, 0);
            }
            state.status = TrackerStatus.State.OK;
            state.message = response.warningMessage() == null ? "" : response.warningMessage();
            state.seeders = response.seeders();
            state.leechers = response.leechers();
            state.peers = response.peers().size();
            state.started = true;
            state.intervalSeconds = response.interval() > 0
                    ? response.interval() : DEFAULT_INTERVAL_SECONDS;
            state.minIntervalSeconds = Math.max(0, response.minInterval());
            EventBus.getInstance().publish(
                    new TrackerResponseEvent(infoHash, trackerUrl, true, response.peers().size(), ""));
            return new Result(true, response.peers(), response.seeders(), response.leechers());
        } finally {
            state.snapshot = new TrackerStatus(trackerUrl, state.status, state.seeders, state.leechers, state.peers,
                    state.lastAttemptMs, state.announces, state.message);
            state.lock.unlock();
        }
    }

    private static boolean isDue(State state, boolean needPeers, long now) {
        if (state.lastAttemptMs < 0) {
            return true;
        }
        long elapsed = now - state.lastAttemptMs;
        if (!state.started) {
            return elapsed >= MIN_RETRY_SECONDS * 1000L;
        }
        long earliest = Math.max(state.minIntervalSeconds, MIN_RETRY_SECONDS);
        long due = needPeers ? earliest : Math.max(state.intervalSeconds, earliest);
        return elapsed >= due * 1000L;
    }

    /**
     * Tell every tracker that has seen us start that the download completed (once per tracker).
     *
     * @param trackerUrls trackers
     */
    public void announceCompleted(Collection<String> trackerUrls) {
        for (String url : trackerUrls) {
            State state = states.get(url);
            if (state == null) {
                continue;
            }
            state.lock.lock();
            try {
                if (!state.started || state.completedSent) {
                    continue;
                }
                try {
                    transport.announce(url, request(AnnounceRequest.Event.COMPLETED));
                    state.completedSent = true;
                } catch (Exception e) {
                    LOGGER.warn("Completed announce to %s failed: %s", diagnosticOrigin(url),
                            e.getClass().getSimpleName());
                }
            } finally {
                state.lock.unlock();
            }
        }
    }

    /**
     * Tell every tracker that has seen us start that we are stopping (once per tracker).
     *
     * @param trackerUrls trackers
     */
    public void announceStopped(Collection<String> trackerUrls) {
        for (String url : trackerUrls) {
            State state = states.get(url);
            if (state == null) {
                continue;
            }
            try {
                state.lock.lockInterruptibly();
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                if (!state.started || state.stoppedSent) {
                    continue;
                }
                state.stoppedSent = true;
                try {
                    transport.announce(url, request(AnnounceRequest.Event.STOPPED));
                } catch (Exception e) {
                    LOGGER.warn("Stopped announce to %s failed: %s", diagnosticOrigin(url),
                            e.getClass().getSimpleName());
                }
            } finally {
                state.lock.unlock();
            }
        }
    }

    /**
     * What is known about each of the given trackers.
     *
     * @param trackerUrls the torrent's trackers
     * @return one status per URL, in the given order
     */
    public List<TrackerStatus> statuses(Collection<String> trackerUrls) {
        List<TrackerStatus> statuses = new java.util.ArrayList<>();
        for (String url : trackerUrls) {
            State state = states.get(url);
            TrackerStatus last = state == null ? null : state.snapshot;
            statuses.add(last == null ? TrackerStatus.notContacted(url) : last);
        }
        return statuses;
    }

    private AnnounceRequest request(AnnounceRequest.Event event) {
        Totals t = totals.get();
        return new AnnounceRequest(infoHash, peerId, port.getAsInt(), t.uploaded(), t.downloaded(),
                t.left(), event);
    }
}
