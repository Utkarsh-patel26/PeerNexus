package com.example.jtorrent.core;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.storage.BlockInfo;
import com.example.jtorrent.storage.BlockRequest;
import com.example.jtorrent.storage.BlockRequestTracker;
import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceSelectionStrategy;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;

/**
 * Request scheduling and pipeline management for block requests.
 */
public class RequestScheduler {
    private static final int PIPELINE_GOAL = 200; // Increased from 50 for better throughput
    private static final int MAX_PIECE_PICKS = 32; // picks of a piece per block before the peer is left for next tick
    /** A peer's pipeline is topped up when this part of it is free (or this many requests), so that requests travel together. */
    private static final int REFILL_FRACTION = 8;
    private static final int MAX_REFILL_STEP = 16;
    /** The most requests in one write. */
    private static final int REQUEST_GROUP = 64;
    private static final int MAX_REQUESTS_PER_PEER = 15; // Increased from 5 for better pipelining
    private final java.util.concurrent.ConcurrentSkipListSet<Integer> startedPieces =
            new java.util.concurrent.ConcurrentSkipListSet<>();
    // guarded by reservationLock: every piece that was chosen once (so it is left out of the next choice) and, of
    // those, the ones whose blocks are all requested
    private final java.util.BitSet excluded = new java.util.BitSet();
    // Whole-piece affinity (guarded by reservationLock): a peer goes on with the piece it is on, and a peer with no piece of
    // its own starts one rather than take blocks out of another peer's, so a piece comes from one source (it is checked
    // as soon as its last block is in, and a bad piece has one peer to blame). Switched off by PEERNEXUS_PIECE_AFFINITY=off.
    private volatile boolean affinity = !"off".equalsIgnoreCase(System.getenv("PEERNEXUS_PIECE_AFFINITY"));
    private final java.util.Map<Integer, InetSocketAddress> pieceOwner = new java.util.HashMap<>();
    // Only a hint. Timeouts invalidate it and selection falls back to the prefix before abandoning a piece.
    private static final class OwnedPiece {
        final int index;
        int nextBlock;

        OwnedPiece(int index) {
            this.index = index;
        }
    }

    private final java.util.Map<InetSocketAddress, OwnedPiece> ownedPiece = new java.util.HashMap<>();
    private final java.util.BitSet fullyRequested = new java.util.BitSet();
    private final java.util.concurrent.ConcurrentLinkedQueue<Integer> released =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    private final java.util.function.IntSupplier requestQueueSize;
    private final BlockRequestTracker requestTracker;
    private final PieceManager pieceManager;
    private final TransferStats transferStats;
    private final Logger logger;
    private final EndgameManager endgame;
    private final PeerWindows windows;
    private volatile PieceManager.BlockFilter pendingWrite = (piece, offset) -> false;
    private final PieceManager.BlockFilter reservationFilter = this::reserved;
    private final java.util.function.LongSupplier clockMillis;

    /**
     * The endgame policy of this scheduler.
     *
     * @return endgame manager
     */
    public EndgameManager endgame() {
        return endgame;
    }

    public RequestScheduler(BlockRequestTracker requestTracker, PieceManager pieceManager,
            TransferStats transferStats, Logger logger) {
        this(requestTracker, pieceManager, transferStats, logger, () -> MAX_REQUESTS_PER_PEER);
    }

    /**
     * Create a scheduler whose per-peer request queue length can change while it runs.
     *
     * @param requestQueueSize block requests kept in flight to each peer
     */
    public RequestScheduler(BlockRequestTracker requestTracker, PieceManager pieceManager,
            TransferStats transferStats, Logger logger, java.util.function.IntSupplier requestQueueSize) {
        this(requestTracker, pieceManager, transferStats, logger, requestQueueSize, null, System::currentTimeMillis);
    }

    /**
     * Create a scheduler that sizes each peer's request queue by what the peer can carry.
     *
     * @param windows the per-peer queue sizes
     * @param clockMillis epoch clock for the time a request was made
     */
    RequestScheduler(BlockRequestTracker requestTracker, PieceManager pieceManager, TransferStats transferStats,
            Logger logger, java.util.function.IntSupplier requestQueueSize, PeerWindows windows,
            java.util.function.LongSupplier clockMillis) {
        this.requestQueueSize = requestQueueSize;
        this.requestTracker = requestTracker;
        this.pieceManager = pieceManager;
        this.transferStats = transferStats;
        this.logger = logger;
        this.windows = windows;
        this.clockMillis = clockMillis;
        this.endgame = new EndgameManager(pieceManager, requestTracker);
        requestTracker.setReleaseListener(released::add);
    }

    /**
     * Tell the scheduler which blocks have arrived but are still waiting to be written: they are not missing, and must
     * not be asked for again.
     *
     * @param pendingWrite whether a block (piece, offset) is waiting for the disk
     */
    public void setPendingWrites(PieceManager.BlockFilter pendingWrite) {
        this.pendingWrite = pendingWrite;
    }

    /** Switch whole-piece affinity on or off (for the measurement in the tests). */
    void useAffinity(boolean on) {
        reservationLock.lock();
        try {
            affinity = on;
            pieceOwner.clear();
            ownedPiece.clear();
        } finally {
            reservationLock.unlock();
        }
    }

    /** Requests to keep outstanding to a peer: what it can carry, or the configured number without measurements. */
    private int queueSizeFor(InetSocketAddress peer) {
        return windows != null ? windows.sizeFor(peer) : Math.max(1, requestQueueSize.getAsInt());
    }

    /** Requests to keep outstanding in all (a fixed number without measurements; the queues alone decide with them). */
    private int pipelineGoal() {
        return windows != null ? Integer.MAX_VALUE : PIPELINE_GOAL;
    }

    /**
     * A block arrived from a peer: learn from how long it took. Call before {@code fulfillBlock} forgets the request.
     *
     * @param peer who sent it
     * @param pieceIndex piece
     * @param offset block offset
     * @param bytes block size
     */
    public void blockReceived(InetSocketAddress peer, int pieceIndex, int offset, int bytes) {
        if (windows == null) {
            return;
        }
        BlockRequest request = requestTracker.findRequest(pieceIndex, offset, peer);
        if (request != null) {
            windows.onBlock(peer, bytes, Math.max(0, clockMillis.getAsLong() - request.getRequestTime()));
        }
    }

    /**
     * A peer disconnected: forget what was learned about it.
     *
     * @param peer the peer
     */
    public void peerGone(InetSocketAddress peer) {
        reservationLock.lock();
        try {
            disown(peer);
        } finally {
            reservationLock.unlock();
        }
        if (windows != null) {
            windows.forget(peer);
        }
    }

    /**
     * Fill one peer's queue now (a block just arrived from it, so there is room).
     *
     * @param activePeer the peer
     */
    public void refill(ActivePeer activePeer) {
        if (activePeer == null || !activePeer.isConnected() || activePeer.isDeprioritized()
                || activePeer.isPeerChoking()) {
            return;
        }
        int room = queueSizeFor(activePeer.getAddress()) - requestTracker.getRequestCount(activePeer.getAddress());
        // ask in groups while plenty is on its way: one packet for several requests, not one for each block that came in
        if (room <= 0 || room < Math.min(MAX_REFILL_STEP, queueSizeFor(activePeer.getAddress()) / REFILL_FRACTION)) {
            return;
        }
        issueRequests(activePeer, room);
    }

    /**
     * Tick the scheduler to fill the request pipeline.
     * 
     * @param activePeers List of active peers eligible for requests
     */
    public void tick(List<ActivePeer> activePeers) {
        if (activePeers == null) {
            logger.debug("[SCHEDULER] tick called with null activePeers list");
            return;
        }

        // Clean up stale requests - remove INDIVIDUAL stale requests, not all from peer
        // This is more efficient and doesn't punish peers for single slow responses
        List<BlockRequest> staleRequests = requestTracker.getStaleRequests();
        int staleCount = 0;
        for (BlockRequest stale : staleRequests) {
            if (stale == null) {
                continue;
            }
            // Remove just this one stale request, not all from the peer
            boolean removed = requestTracker.cancelRequest(stale);
            if (removed) {
                staleCount++;
                if (windows != null) {
                    windows.onTimeout(stale.getPeer());
                }
                logger.debug("Stale request removed: piece=%d offset=%d peer=%s (timeout after 15s)",
                        stale.getPieceIndex(), stale.getOffset(), stale.getPeer());
            }
        }
        if (staleCount > 0) {
            logger.info("[SCHEDULER] Cleaned up %d stale requests", staleCount);
        }

        if (activePeers.isEmpty()) {
            return;
        }

        // Fill pipeline to goal
        int currentRequests = requestTracker.getTotalRequestCount();
        if (currentRequests >= pipelineGoal()) {
            return; // Pipeline is full
        }

        logger.debug("[SCHEDULER] Processing %d active peers, current pipeline: %d/%d",
                activePeers.size(), currentRequests, pipelineGoal());

        // Issue requests to active peers
        int requestsIssued = 0;
        for (ActivePeer activePeer : activePeers) {
            // CRITICAL: Skip disconnected peers first to avoid "Not connected" errors
            if (!activePeer.isConnected()) {
                logger.debug("[SCHEDULER] Skipping disconnected peer %s", activePeer.getAddress());
                continue;
            }

            if (activePeer.isDeprioritized()) {
                logger.debug("[SCHEDULER] Skipping deprioritized peer %s", activePeer.getAddress());
                continue; // Skip deprioritized peers
            }

            if (activePeer.isPeerChoking()) {
                logger.debug("[SCHEDULER] Skipping choking peer %s", activePeer.getAddress());
                continue; // Peer is choking us
            }

            int peerRequestCount = requestTracker.getRequestCount(activePeer.getAddress());
            int queueSize = queueSizeFor(activePeer.getAddress());
            if (peerRequestCount >= queueSize) {
                logger.debug("[SCHEDULER] Peer %s has max requests (%d)",
                        activePeer.getAddress(), peerRequestCount);
                continue; // Peer has enough pending requests
            }

            // Issue up to MAX_REQUESTS_PER_PEER per peer
            int requestsToIssue = queueSize - peerRequestCount;
            logger.debug("[SCHEDULER] Issuing up to %d requests to peer %s (current: %d)",
                    requestsToIssue, activePeer.getAddress(), peerRequestCount);

            requestsIssued += issueRequests(activePeer, requestsToIssue);
        }

        if (requestsIssued > 0) {
            logger.debug("[SCHEDULER] Issued %d new requests, pipeline now: %d/%d",
                    requestsIssued, requestTracker.getTotalRequestCount(), pipelineGoal());
        }
    }

    /**
     * Issue a single request to the specified peer.
     * 
     * @param activePeer The peer to send request to
     * @return true if request was issued, false otherwise
     */
    // On Java 21 a monitor pins the virtual peer worker while the piece map is waiting for a disk write.
    private final java.util.concurrent.locks.ReentrantLock reservationLock = new java.util.concurrent.locks.ReentrantLock();

    private boolean issueRequestToPeer(ActivePeer activePeer) {
        return issueRequests(activePeer, 1) == 1;
    }

    /** Choose up to so many blocks for a peer and ask for them. @return how many were asked for */
    private int issueRequests(ActivePeer activePeer, int wanted) {
        int issued = 0;
        List<BlockRequest> group = new java.util.ArrayList<>(Math.min(Math.max(wanted, 1), REQUEST_GROUP));
        while (issued < wanted) {
            group.clear();
            while (group.size() < REQUEST_GROUP && issued + group.size() < wanted) {
                BlockRequest request = reserve(activePeer);
                if (request == null) {
                    break;
                }
                group.add(request);
            }
            if (group.isEmpty() || !ask(activePeer, group)) {
                break;
            }
            issued += group.size();
            if (group.size() < REQUEST_GROUP) {
                break;
            }
        }
        return issued;
    }

    private boolean ask(ActivePeer activePeer, List<BlockRequest> group) {
        List<Message> messages = new java.util.ArrayList<>(group.size());
        for (BlockRequest request : group) {
            messages.add(Message.request(request.getPieceIndex(), request.getOffset(), request.getLength()));
        }
        try {
            activePeer.getConnection().sendAll(messages);
        } catch (IOException e) {
            reservationLock.lock();
            try {
                group.forEach(requestTracker::cancelRequest);
            } finally {
                reservationLock.unlock();
            }
            logger.warn("[ISSUE_REQUEST] FAILED to send %d requests to peer %s: %s", group.size(), activePeer.getAddress(),
                    e.getMessage());
            activePeer.recordFailure();
            return false;
        }
        group.forEach(request -> transferStats.recordDownloadRequest());
        activePeer.setLastRequestTime(System.currentTimeMillis());
        endgame.update();
        return true;
    }

    /** Choose the next block for a peer and record that it is asked for it. @return null when there is none for it now */
    private BlockRequest reserve(ActivePeer activePeer) {
        if (activePeer == null) {
            logger.debug("[ISSUE_REQUEST] activePeer is null");
            return null;
        }

        // CRITICAL: Check connection health before attempting to send
        if (!activePeer.isConnected()) {
            logger.debug("[ISSUE_REQUEST] Peer %s is not connected", activePeer.getAddress());
            return null;
        }

        PeerConnection peer = activePeer.getConnection();
        InetSocketAddress peerAddress = activePeer.getAddress();

        if (peer == null || peerAddress == null) {
            logger.debug("[ISSUE_REQUEST] peer or peerAddress is null");
            return null;
        }

        // Get peer's bitfield
        java.util.BitSet peerBitfield = activePeer.schedulingBitfield();
        if (peerBitfield == null) {
            logger.debug("[ISSUE_REQUEST] Peer %s has no bitfield", peerAddress);
            return null; // No bitfield yet
        }

        // choosing the block and recording the request are one step: the scheduler thread and a peer's receive
        // thread both issue requests, and a block picked by one must never be picked by the other
        BlockInfo block;
        BlockRequest request;
        reservationLock.lock();
        try {
            // Both the tick and the receiver may have observed the same free slot.
            if (requestTracker.getRequestCount(peerAddress) >= queueSizeFor(peerAddress)
                    || requestTracker.getTotalRequestCount() >= pipelineGoal() || activePeer.isPeerChoking()) {
                return null;
            }
            block = nextRegularBlock(peerBitfield, peerAddress);
            if (block == null && !pieceManager.fillingPlaybackWindow() && endgame.update()) {
                // every remaining block is already requested: ask this peer for one somebody else was asked for
                block = endgame.duplicateBlockFor(peerAddress, peerBitfield).orElse(null);
                if (block != null) {
                    logger.debug("[ISSUE_REQUEST] endgame duplicate %d:%d to %s", block.pieceIndex(),
                            block.offset(), peerAddress);
                }
            }
            if (block == null) {
                return null;
            }
            request = new BlockRequest(block.pieceIndex(), block.offset(), block.length(), peerAddress,
                    clockMillis.getAsLong());
            if (!requestTracker.addRequest(request)) {
                return null; // a limit is reached: asking anyway would send the same block again and again
            }
            OwnedPiece mine = ownedPiece.get(peerAddress);
            if (mine != null && mine.index == block.pieceIndex()) {
                mine.nextBlock = block.offset() / PieceManager.BLOCK_SIZE + 1;
            }
        } finally {
            reservationLock.unlock();
        }

        return request;
    }

    /** Free slots left over from the previous playhead without cancelling verified or pending writes. */
    public List<BlockRequest> releaseOutside(java.util.BitSet window) {
        List<BlockRequest> dropped = new java.util.ArrayList<>();
        reservationLock.lock();
        try {
            for (BlockRequest request : requestTracker.getAllRequests()) {
                if (!window.get(request.getPieceIndex()) && requestTracker.cancelRequest(request)) {
                    dropped.add(request);
                }
            }
        } finally {
            reservationLock.unlock();
        }
        return dropped;
    }

    /** The next block nobody has been asked for, by priority and the piece selection strategy; null if there is none. */
    private BlockInfo nextRegularBlock(java.util.BitSet peerBitfield, InetSocketAddress peerAddress) {
        // pieces that got a request dropped (a timeout, a peer that left) have blocks to ask for again
        for (Integer piece; (piece = released.poll()) != null;) {
            InetSocketAddress owner = pieceOwner.get(piece);
            if (owner != null) {
                ownedPiece.get(owner).nextBlock = 0;
            }
            if (fullyRequested.get(piece)) {
                fullyRequested.clear(piece);
                startedPieces.add(piece);
            }
        }
        // Pieces a stream is waiting for come first, lowest index first
        BlockInfo priorityBlock = pieceManager.nextPriorityBlock(peerBitfield, reservationFilter);
        if (priorityBlock != null) {
            return priorityBlock;
        }
        if (pieceManager.fillingPlaybackWindow()) {
            return null;
        }
        // the peer goes on with the piece it is on
        OwnedPiece mine = affinity ? ownedPiece.get(peerAddress) : null;
        if (mine != null) {
            if (peerBitfield.get(mine.index) && pieceManager.isWanted(mine.index)) {
                BlockInfo block = pieceManager.nextMissingBlock(mine.index, mine.nextBlock, reservationFilter);
                if (block != null) {
                    return block;
                }
            }
            disown(peerAddress);
        }
        // Strict priority: finish a piece that was started before starting another, so pieces complete (and can be
        // verified, shared and streamed) instead of every request opening a new piece. Only pieces that still have a
        // block nobody was asked for are looked at: one whose blocks are all requested leaves this set until a request
        // for it is dropped, so the cost of a choice does not grow with the number of pieces in flight.
        // With affinity, a piece that another peer is on is left to it in the first pass and shared in the second one, below.
        BlockInfo taken = firstBlockOfStartedPiece(peerBitfield, peerAddress, !affinity);
        if (taken != null) {
            return taken;
        }
        PieceSelectionStrategy strategy = pieceManager.getRecommendedStrategy();
        // The strategy may pick a piece whose blocks were all asked for already (a random pick, or a piece another
        // peer is on): ask again, a bounded number of times, instead of giving the peer nothing this tick.
        // Pieces that are started or fully requested are left out of the choice, so a pick is a piece nobody is on.
        for (int attempt = 0; attempt < MAX_PIECE_PICKS; attempt++) {
            int pieceIndex = pieceManager.selectPiece(peerBitfield, strategy, excluded);
            if (pieceIndex < 0) {
                logger.debug("[ISSUE_REQUEST] No new piece for peer %s (strategy: %s)", peerAddress, strategy);
                break; // no new piece to start: the pieces other peers are on are shared below
            }
            BlockInfo block = firstUnrequestedBlock(pieceIndex);
            excluded.set(pieceIndex);
            if (block != null) {
                startedPieces.add(pieceIndex);
                own(peerAddress, pieceIndex);
                return block;
            }
            fullyRequested.set(pieceIndex);
        }
        // nothing new to start: help with a piece another peer is on rather than leave this peer idle
        return affinity ? firstBlockOfStartedPiece(peerBitfield, peerAddress, true) : null;
    }

    /** The first block nobody was asked for of a started piece this peer has; with {@code shared}, of any peer's piece too. */
    private BlockInfo firstBlockOfStartedPiece(java.util.BitSet peerBitfield, InetSocketAddress peerAddress, boolean shared) {
        for (Integer started : startedPieces) {
            if (!peerBitfield.get(started) || !pieceManager.isWanted(started)) {
                continue;
            }
            if (!shared && pieceOwner.containsKey(started)) {
                continue;
            }
            BlockInfo block = firstUnrequestedBlock(started);
            if (block != null) {
                if (affinity && !pieceOwner.containsKey(started)) {
                    own(peerAddress, started);
                }
                return block;
            }
            startedPieces.remove(started);
            disownPiece(started);
            if (pieceManager.getPieceState(started) == com.example.jtorrent.storage.PieceState.COMPLETE) {
                excluded.clear(started);
            } else {
                fullyRequested.set(started);
            }
        }
        return null;
    }

    private void own(InetSocketAddress peer, int piece) {
        if (!affinity) {
            return;
        }
        disown(peer);
        pieceOwner.put(piece, peer);
        ownedPiece.put(peer, new OwnedPiece(piece));
    }

    private void disown(InetSocketAddress peer) {
        OwnedPiece piece = ownedPiece.remove(peer);
        if (piece != null) {
            pieceOwner.remove(piece.index, peer);
        }
    }

    private void disownPiece(int piece) {
        InetSocketAddress peer = pieceOwner.remove(piece);
        if (peer != null) {
            ownedPiece.remove(peer);
        }
    }

    /**
     * A piece went back to missing (it failed verification): it can be chosen again from scratch.
     *
     * @param pieceIndex the piece
     */
    public void pieceReset(int pieceIndex) {
        reservationLock.lock();
        try {
            excluded.clear(pieceIndex);
            fullyRequested.clear(pieceIndex);
            startedPieces.remove(pieceIndex);
            disownPiece(pieceIndex);
            endgame.reset();
        } finally {
            reservationLock.unlock();
        }
    }

    /** Forget which pieces were started (after a recheck the picture of what is missing is new). */
    public void resetAll() {
        reservationLock.lock();
        try {
            excluded.clear();
            fullyRequested.clear();
            startedPieces.clear();
            pieceOwner.clear();
            ownedPiece.clear();
        } finally {
            reservationLock.unlock();
        }
        endgame.reset();
    }

    /** First missing block of a piece that nobody has been asked for yet, or null. */
    private BlockInfo firstUnrequestedBlock(int pieceIndex) {
        return pieceManager.nextMissingBlock(pieceIndex, reservationFilter);
    }

    private boolean reserved(int piece, int offset) {
        return requestTracker.isRequested(piece, offset) || pendingWrite.skip(piece, offset);
    }

    /**
     * Called when a PIECE is received to issue more requests immediately.
     * 
     * @param activePeers List of active peers
     */
    public void issueMoreRequests(List<ActivePeer> activePeers) {
        if (activePeers == null) {
            return;
        }

        // Same logic as tick, but only called when pipeline has capacity
        int currentRequests = requestTracker.getTotalRequestCount();
        if (currentRequests >= PIPELINE_GOAL) {
            return;
        }

        // Quick refill for responsive downloading
        for (ActivePeer activePeer : activePeers) {
            if (activePeer == null) {
                continue;
            }
            // CRITICAL: Skip disconnected peers
            if (!activePeer.isConnected()) {
                continue;
            }
            if (activePeer.isDeprioritized() || activePeer.isPeerChoking()) {
                continue;
            }

            int peerRequestCount = requestTracker.getRequestCount(activePeer.getAddress());
            if (peerRequestCount < Math.max(1, requestQueueSize.getAsInt())) {
                issueRequestToPeer(activePeer);
            }
        }
    }
}
