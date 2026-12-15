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
    private static final int MAX_REQUESTS_PER_PEER = 15; // Increased from 5 for better pipelining
    private final java.util.concurrent.ConcurrentSkipListSet<Integer> startedPieces =
            new java.util.concurrent.ConcurrentSkipListSet<>();

    private final java.util.function.IntSupplier requestQueueSize;
    private final BlockRequestTracker requestTracker;
    private final PieceManager pieceManager;
    private final TransferStats transferStats;
    private final Logger logger;
    private final EndgameManager endgame;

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
        this.requestQueueSize = requestQueueSize;
        this.requestTracker = requestTracker;
        this.pieceManager = pieceManager;
        this.transferStats = transferStats;
        this.logger = logger;
        this.endgame = new EndgameManager(pieceManager, requestTracker);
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

        if (activePeers.isEmpty()) {
            logger.debug("[SCHEDULER] No active peers available for requests");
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
            boolean removed = requestTracker.fulfillRequest(stale.getPieceIndex(), stale.getOffset());
            if (removed) {
                staleCount++;
                logger.debug("Stale request removed: piece=%d offset=%d peer=%s (timeout after 15s)",
                        stale.getPieceIndex(), stale.getOffset(), stale.getPeer());
            }
        }
        if (staleCount > 0) {
            logger.info("[SCHEDULER] Cleaned up %d stale requests", staleCount);
        }

        // Fill pipeline to goal
        int currentRequests = requestTracker.getTotalRequestCount();
        if (currentRequests >= PIPELINE_GOAL) {
            return; // Pipeline is full
        }

        logger.debug("[SCHEDULER] Processing %d active peers, current pipeline: %d/%d",
                activePeers.size(), currentRequests, PIPELINE_GOAL);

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
            int queueSize = Math.max(1, requestQueueSize.getAsInt());
            if (peerRequestCount >= queueSize) {
                logger.debug("[SCHEDULER] Peer %s has max requests (%d)",
                        activePeer.getAddress(), peerRequestCount);
                continue; // Peer has enough pending requests
            }

            // Issue up to MAX_REQUESTS_PER_PEER per peer
            int requestsToIssue = queueSize - peerRequestCount;
            logger.debug("[SCHEDULER] Issuing up to %d requests to peer %s (current: %d)",
                    requestsToIssue, activePeer.getAddress(), peerRequestCount);

            for (int i = 0; i < requestsToIssue; i++) {
                if (requestTracker.getTotalRequestCount() >= PIPELINE_GOAL) {
                    break; // Pipeline full
                }

                boolean success = issueRequestToPeer(activePeer);
                if (success) {
                    requestsIssued++;
                } else {
                    logger.debug("[SCHEDULER] Failed to issue request to peer %s", activePeer.getAddress());
                    break; // No more blocks available for this peer
                }
            }
        }

        if (requestsIssued > 0) {
            logger.info("[SCHEDULER] Issued %d new requests, pipeline now: %d/%d",
                    requestsIssued, requestTracker.getTotalRequestCount(), PIPELINE_GOAL);
        }
    }

    /**
     * Issue a single request to the specified peer.
     * 
     * @param activePeer The peer to send request to
     * @return true if request was issued, false otherwise
     */
    private final Object reservationLock = new Object();

    private boolean issueRequestToPeer(ActivePeer activePeer) {
        if (activePeer == null) {
            logger.debug("[ISSUE_REQUEST] activePeer is null");
            return false;
        }

        // CRITICAL: Check connection health before attempting to send
        if (!activePeer.isConnected()) {
            logger.debug("[ISSUE_REQUEST] Peer %s is not connected", activePeer.getAddress());
            return false;
        }

        PeerConnection peer = activePeer.getConnection();
        InetSocketAddress peerAddress = activePeer.getAddress();

        if (peer == null || peerAddress == null) {
            logger.debug("[ISSUE_REQUEST] peer or peerAddress is null");
            return false;
        }

        // Get peer's bitfield
        java.util.BitSet peerBitfield = activePeer.getBitfield();
        if (peerBitfield == null) {
            logger.debug("[ISSUE_REQUEST] Peer %s has no bitfield", peerAddress);
            return false; // No bitfield yet
        }

        // choosing the block and recording the request are one step: the scheduler thread and a peer's receive
        // thread both issue requests, and a block picked by one must never be picked by the other
        BlockInfo block;
        BlockRequest request;
        synchronized (reservationLock) {
            block = nextRegularBlock(peerBitfield, peerAddress);
            if (block == null && endgame.update()) {
                // every remaining block is already requested: ask this peer for one somebody else was asked for
                block = endgame.duplicateBlockFor(peerAddress, peerBitfield).orElse(null);
                if (block != null) {
                    logger.debug("[ISSUE_REQUEST] endgame duplicate %d:%d to %s", block.pieceIndex(),
                            block.offset(), peerAddress);
                }
            }
            if (block == null) {
                return false;
            }
            request = new BlockRequest(block.pieceIndex(), block.offset(), block.length(), peerAddress);
            if (!requestTracker.addRequest(request)) {
                return false; // a limit is reached: asking anyway would send the same block again and again
            }
        }

        // Create and send REQUEST message
        byte[] payload = new byte[12];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(payload);
        buf.putInt(block.pieceIndex());
        buf.putInt(block.offset());
        buf.putInt(block.length());

        try {
            peer.send(new Message(Message.REQUEST, payload));
            transferStats.recordDownloadRequest();

            activePeer.setLastRequestTime(System.currentTimeMillis());

            logger.info("[ISSUE_REQUEST] SUCCESS - Sent REQUEST to %s for piece %d offset %d length %d",
                    peerAddress, block.pieceIndex(), block.offset(), block.length());
            endgame.update();
            return true;

        } catch (IOException e) {
            synchronized (reservationLock) {
                requestTracker.cancelRequest(request);
            }
            logger.warn("[ISSUE_REQUEST] FAILED to send REQUEST to peer %s: %s", peerAddress, e.getMessage());
            activePeer.recordFailure();
            return false;
        }
    }

    /** The next block nobody has been asked for, by priority and the piece selection strategy; null if there is none. */
    private BlockInfo nextRegularBlock(java.util.BitSet peerBitfield, InetSocketAddress peerAddress) {
        // Pieces a stream is waiting for come first, lowest index first
        for (int priorityPiece : pieceManager.getPriorityCandidates(peerBitfield)) {
            BlockInfo block = firstUnrequestedBlock(priorityPiece);
            if (block != null) {
                return block;
            }
        }
        // Strict priority: finish a piece that was started before starting another, so pieces complete (and can be
        // verified, shared and streamed) instead of every request opening a new piece.
        for (Integer started : startedPieces) {
            if (!peerBitfield.get(started) || !pieceManager.isWanted(started)) {
                continue;
            }
            BlockInfo block = firstUnrequestedBlock(started);
            if (block != null) {
                return block;
            }
            if (pieceManager.getMissingBlocks(started).isEmpty()) {
                startedPieces.remove(started);
            }
        }
        PieceSelectionStrategy strategy = pieceManager.getRecommendedStrategy();
        // The strategy may pick a piece whose blocks were all asked for already (a random pick, or a piece another
        // peer is on): ask again, a bounded number of times, instead of giving the peer nothing this tick.
        // The pieces already started were tried above and have nothing left to ask for: they are not candidates, so a
        // pick is a piece nobody has been asked for, and one pick is nearly always enough.
        java.util.BitSet skip = new java.util.BitSet();
        for (Integer started : startedPieces) {
            skip.set(started);
        }
        for (int attempt = 0; attempt < MAX_PIECE_PICKS; attempt++) {
            int pieceIndex = pieceManager.selectPiece(peerBitfield, strategy, skip);
            if (pieceIndex < 0) {
                logger.debug("[ISSUE_REQUEST] No suitable piece for peer %s (strategy: %s)", peerAddress, strategy);
                return null;
            }
            BlockInfo block = firstUnrequestedBlock(pieceIndex);
            if (block != null) {
                startedPieces.add(pieceIndex);
                return block;
            }
            skip.set(pieceIndex);
        }
        return null;
    }

    /** First missing block of a piece that nobody has been asked for yet, or null. */
    private BlockInfo firstUnrequestedBlock(int pieceIndex) {
        for (BlockInfo candidate : pieceManager.getMissingBlocks(pieceIndex)) {
            if (!requestTracker.isRequested(candidate.pieceIndex(), candidate.offset())) {
                return candidate;
            }
        }
        return null;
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
