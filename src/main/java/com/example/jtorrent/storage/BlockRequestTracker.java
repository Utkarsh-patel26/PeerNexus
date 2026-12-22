package com.example.jtorrent.storage;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tracks outstanding block requests for pipelining across multiple peers.
 * Enables requesting many blocks in parallel for maximum throughput.
 */
public class BlockRequestTracker {

    private static final long REQUEST_TIMEOUT_MS = 15000; // 15 seconds (reduced from 30s for faster recovery)
    private static final int MAX_REQUESTS_PER_PEER = 25;
    private static final int MAX_TOTAL_REQUESTS = 200;

    private static final long SCAN_EVERY_MS = 250;
    private long lastScan = Long.MIN_VALUE;
    private final java.util.function.LongSupplier requestTimeoutMs;
    private volatile int maxPerPeer = MAX_REQUESTS_PER_PEER;
    private volatile int maxTotal = MAX_TOTAL_REQUESTS;
    private volatile java.util.function.ToLongFunction<InetSocketAddress> peerTimeout;
    private volatile java.util.function.LongSupplier clock = System::currentTimeMillis;
    private volatile java.util.function.IntConsumer releaseListener = piece -> {
    };

    // Everything below is guarded by "this". The requests are indexed two ways so that "is this block asked for",
    // "how many does this peer have" and "drop this peer's requests" cost the size of the answer, not of the whole
    // pipeline. Requests are compared by identity: two peers asked for the same block are two requests.
    private final Map<Long, List<BlockRequest>> byBlock = new HashMap<>();
    private final Map<InetSocketAddress, List<BlockRequest>> byPeer = new HashMap<>();
    private int total;

    /** Create a tracker with the default 15 s request timeout. */
    public BlockRequestTracker() {
        this(REQUEST_TIMEOUT_MS);
    }

    /**
     * Create a tracker.
     *
     * @param requestTimeoutMs how long a request may stay unanswered before it is stale
     */
    public BlockRequestTracker(long requestTimeoutMs) {
        this(() -> requestTimeoutMs);
    }

    /**
     * Create a tracker whose timeout can change while it runs (the settings dialog).
     *
     * @param requestTimeoutMs supplies how long a request may stay unanswered before it is stale
     */
    public BlockRequestTracker(java.util.function.LongSupplier requestTimeoutMs) {
        this.requestTimeoutMs = requestTimeoutMs;
    }

    /**
     * Change how many requests may be outstanding (defaults 25 per peer and 200 in all).
     *
     * @param perPeer most outstanding requests to one peer
     * @param all most outstanding requests in all
     */
    public void setLimits(int perPeer, int all) {
        this.maxPerPeer = Math.max(1, perPeer);
        this.maxTotal = Math.max(1, all);
    }

    /**
     * Use another clock for the age of requests (tests).
     *
     * @param epochMillis the clock, on the scale of {@link BlockRequest#getRequestTime()}
     */
    public void setClock(java.util.function.LongSupplier epochMillis) {
        this.clock = epochMillis;
    }

    /**
     * Let each peer have its own time limit for a request (never longer than the general one).
     *
     * @param timeoutFor milliseconds a request to the given peer may stay unanswered
     */
    public void setPeerTimeout(java.util.function.ToLongFunction<InetSocketAddress> timeoutFor) {
        this.peerTimeout = timeoutFor;
    }

    /**
     * The outstanding request for a block made to a particular peer.
     *
     * @param pieceIndex piece
     * @param offset block offset
     * @param peer who was asked
     * @return the request, or null if there is none
     */
    public synchronized BlockRequest findRequest(int pieceIndex, int offset, InetSocketAddress peer) {
        List<BlockRequest> asked = byBlock.get(key(pieceIndex, offset));
        if (asked != null) {
            for (BlockRequest request : asked) {
                if (request.getPeer().equals(peer)) {
                    return request;
                }
            }
        }
        return null;
    }

    /** Unique per (piece, offset) and well spread: the plain pair hashes as piece XOR offset, which collides a lot. */
    private static long key(int pieceIndex, int offset) {
        return (((long) pieceIndex << 32) | (offset & 0xFFFFFFFFL)) * 0x9E3779B97F4A7C15L;
    }

    /**
     * Be told when a request is dropped without its block having arrived (cancelled, timed out, or its peer left):
     * the block can be asked for again. Called with the piece index while the tracker's lock is held, so it must not
     * take locks of its own.
     *
     * @param listener receives the piece index
     */
    public void setReleaseListener(java.util.function.IntConsumer listener) {
        this.releaseListener = listener;
    }

    /**
     * Add a block request.
     *
     * @param request the request
     * @return true if added, false if a limit is reached (the caller must not send it then)
     */
    public synchronized boolean addRequest(BlockRequest request) {
        if (total >= maxTotal) {
            return false;
        }
        List<BlockRequest> mine = byPeer.computeIfAbsent(request.getPeer(), p -> new ArrayList<>());
        if (mine.size() >= maxPerPeer) {
            if (mine.isEmpty()) {
                byPeer.remove(request.getPeer());
            }
            return false;
        }
        mine.add(request);
        byBlock.computeIfAbsent(key(request.getPieceIndex(), request.getOffset()), k -> new ArrayList<>(1)).add(request);
        total++;
        return true;
    }

    /**
     * Mark a block request as fulfilled.
     *
     * @param pieceIndex piece index
     * @param offset     block offset
     * @return true if request was found and fulfilled
     */
    public synchronized boolean fulfillRequest(int pieceIndex, int offset) {
        List<BlockRequest> asked = byBlock.get(key(pieceIndex, offset));
        if (asked == null || asked.isEmpty()) {
            return false;
        }
        BlockRequest request = asked.get(0);
        request.markFulfilled();
        return removeRequest(request);
    }

    /**
     * Forget a request that was never sent (sending it failed), so the block can be asked for again.
     *
     * @param request the request recorded before sending
     * @return true if it was outstanding
     */
    public synchronized boolean cancelRequest(BlockRequest request) {
        return removeRequest(request);
    }

    private static boolean removeIdentity(List<BlockRequest> list, BlockRequest request) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == request) {
                list.remove(i);
                return true;
            }
        }
        return false;
    }

    private boolean removeRequest(BlockRequest request) {
        long key = key(request.getPieceIndex(), request.getOffset());
        List<BlockRequest> asked = byBlock.get(key);
        if (asked == null || !removeIdentity(asked, request)) {
            return false;
        }
        if (asked.isEmpty()) {
            byBlock.remove(key);
        }
        retireRequest(request);
        return true;
    }

    // The caller has already removed this exact request from the block index.
    private void retireRequest(BlockRequest request) {
        List<BlockRequest> mine = byPeer.get(request.getPeer());
        if (mine != null) {
            removeIdentity(mine, request);
            if (mine.isEmpty()) {
                byPeer.remove(request.getPeer());
            }
        }
        total--;
        if (!request.isFulfilled()) {
            releaseListener.accept(request.getPieceIndex());
        }
    }

    /**
     * Get stale requests that have timed out.
     *
     * @return list of stale requests
     */
    public synchronized List<BlockRequest> getStaleRequests() {
        if (total == 0) {
            return List.of();
        }
        long now = clock.getAsLong();
        // Going through every outstanding request on each tick of the scheduler was a fifth of the CPU of a busy
        // download; a timeout is seconds, so looking a few times a second finds the same requests.
        if (lastScan != Long.MIN_VALUE && now >= lastScan && now - lastScan < SCAN_EVERY_MS) {
            return List.of();
        }
        lastScan = now;
        long timeout = requestTimeoutMs.getAsLong();
        java.util.function.ToLongFunction<InetSocketAddress> perPeer = peerTimeout;
        List<BlockRequest> stale = null;
        for (List<BlockRequest> mine : byPeer.values()) {
            long limit = mine.isEmpty() || perPeer == null ? timeout
                    : Math.min(timeout, perPeer.applyAsLong(mine.get(0).getPeer()));
            for (BlockRequest request : mine) {
                if (request.isStale(limit, now)) {
                    if (stale == null) {
                        stale = new ArrayList<>();
                    }
                    stale.add(request);
                }
            }
        }
        return stale == null ? List.of() : stale;
    }

    /**
     * Cancel all requests for a specific peer.
     *
     * @param peer the peer address
     * @return number of requests cancelled
     */
    public synchronized int cancelPeerRequests(InetSocketAddress peer) {
        List<BlockRequest> mine = byPeer.get(peer);
        if (mine == null) {
            return 0;
        }
        int cancelled = 0;
        for (BlockRequest request : new ArrayList<>(mine)) {
            if (removeRequest(request)) {
                cancelled++;
            }
        }
        return cancelled;
    }

    /**
     * Check if a block is already requested.
     *
     * @param pieceIndex piece index
     * @param offset     block offset
     * @return true if already requested
     */
    public synchronized boolean isRequested(int pieceIndex, int offset) {
        List<BlockRequest> asked = byBlock.get(key(pieceIndex, offset));
        if (asked == null) {
            return false;
        }
        for (BlockRequest request : asked) {
            if (!request.isFulfilled()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Get number of outstanding requests for a peer.
     *
     * @param peer peer address
     * @return request count
     */
    public synchronized int getRequestCount(InetSocketAddress peer) {
        List<BlockRequest> mine = byPeer.get(peer);
        return mine == null ? 0 : mine.size();
    }

    /**
     * Get total outstanding requests.
     *
     * @return total count
     */
    public synchronized int getTotalRequestCount() {
        return total;
    }

    /** Clear all requests. */
    public synchronized void clear() {
        byBlock.clear();
        byPeer.clear();
        total = 0;
    }

    /**
     * Get all active requests.
     *
     * @return list of requests
     */
    public synchronized List<BlockRequest> getAllRequests() {
        List<BlockRequest> all = new ArrayList<>(total);
        for (List<BlockRequest> mine : byPeer.values()) {
            all.addAll(mine);
        }
        all.sort(java.util.Comparator.comparingLong(BlockRequest::getRequestTime));
        return all;
    }

    /** Check endgame eligibility without constructing a list for every missing block. */
    public synchronized boolean canDuplicate(int piece, int offset, InetSocketAddress peer, int limit) {
        List<BlockRequest> asked = byBlock.get(key(piece, offset));
        if (asked == null) {
            return false;
        }
        int outstanding = 0;
        for (BlockRequest request : asked) {
            if (!request.isFulfilled() && (peer.equals(request.getPeer()) || ++outstanding >= limit)) {
                return false;
            }
        }
        return outstanding > 0;
    }

    /**
     * Peers a block has been requested from.
     *
     * @param pieceIndex piece
     * @param offset block offset
     * @return the peers, in request order
     */
    public synchronized List<InetSocketAddress> requestersOf(int pieceIndex, int offset) {
        List<InetSocketAddress> peers = new ArrayList<>();
        List<BlockRequest> asked = byBlock.get(key(pieceIndex, offset));
        if (asked != null) {
            for (BlockRequest request : asked) {
                if (!request.isFulfilled()) {
                    peers.add(request.getPeer());
                }
            }
        }
        return peers;
    }

    /**
     * A block arrived: forget every request for it.
     *
     * @param pieceIndex piece
     * @param offset block offset
     * @param from the peer that sent it
     * @return the other peers the block was requested from (they should be sent CANCEL)
     */
    public synchronized List<InetSocketAddress> fulfillBlock(int pieceIndex, int offset, InetSocketAddress from) {
        // Delivery retires the entire group, including endgame duplicates.
        List<BlockRequest> asked = byBlock.remove(key(pieceIndex, offset));
        if (asked == null) {
            return List.of();
        }
        List<InetSocketAddress> others = null;
        for (int i = 0; i < asked.size(); i++) {
            BlockRequest request = asked.get(i);
            request.markFulfilled();
            retireRequest(request);
            if (!request.getPeer().equals(from)) {
                if (others == null) {
                    others = new ArrayList<>();
                }
                if (!others.contains(request.getPeer())) {
                    others.add(request.getPeer());
                }
            }
        }
        return others == null ? List.of() : others;
    }
}
