package com.example.jtorrent.core;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.storage.BlockInfo;
import com.example.jtorrent.storage.BlockRequestTracker;
import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceState;
import java.net.InetSocketAddress;
import java.util.BitSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Endgame mode. As soon as every block still missing has been requested from somebody, the last blocks are requested from
 * other peers too, so one slow peer cannot hold up the finish. A block is asked of at most three peers, never twice of the
 * same peer; when it arrives the scheduler cancels the other requests. The requests themselves live in the
 * {@link BlockRequestTracker}.
 */
public class EndgameManager {

    private static final Logger logger = Logger.getLogger(EndgameManager.class);

    /** Most peers one block is requested from. */
    private static final int MAX_REQUESTERS = 3;

    private final PieceManager pieceManager;
    private final BlockRequestTracker requestTracker;
    private final AtomicBoolean active = new AtomicBoolean();
    private volatile int unrequestedHint;

    /**
     * Create the manager.
     *
     * @param pieceManager what is still missing
     * @param requestTracker what is already requested, and from whom
     */
    public EndgameManager(PieceManager pieceManager, BlockRequestTracker requestTracker) {
        this.pieceManager = pieceManager;
        this.requestTracker = requestTracker;
    }

    /**
     * Enter endgame if every missing block of every wanted piece has been requested.
     *
     * @return whether endgame is active
     */
    public boolean update() {
        if (active.get()) {
            return true;
        }
        if (pieceManager.isComplete()) {
            return false;
        }
        // Look first where a block nobody was asked for was found last time, and on from there: while a download is
        // running that is almost always still the place, so this costs one piece, not all the pieces in flight.
        int start = Math.max(0, unrequestedHint);
        boolean anyMissing = false;
        for (int pass = 0; pass < 2; pass++) {
            int from = pass == 0 ? start : 0;
            int to = pass == 0 ? Integer.MAX_VALUE : start;
            for (int piece = pieceManager.nextIncompletePiece(from); piece >= 0 && piece < to;
                    piece = pieceManager.nextIncompletePiece(piece + 1)) {
                if (!pieceManager.isWanted(piece)) {
                    continue;
                }
                if (pieceManager.nextMissingBlock(piece, requestTracker::isRequested) != null) {
                    unrequestedHint = piece;
                    return false; // a block nobody was asked for
                }
                anyMissing = anyMissing || pieceManager.nextMissingBlock(piece, (p, o) -> false) != null;
            }
        }
        if (anyMissing && active.compareAndSet(false, true)) {
            logger.info("Endgame: every remaining block has been requested, asking other peers for the same blocks");
        }
        return active.get();
    }

    /**
     * Whether endgame is active.
     *
     * @return true in endgame
     */
    public boolean isActive() {
        return active.get();
    }

    /**
     * A block this peer can be asked for in addition to those already outstanding: the oldest outstanding block the peer
     * has not been asked for and that fewer than three peers have been asked for.
     *
     * @param peer the peer to ask
     * @param peerBitfield the pieces it has
     * @return the block, empty if there is none or endgame is not active
     */
    public Optional<BlockInfo> duplicateBlockFor(InetSocketAddress peer, BitSet peerBitfield) {
        if (!active.get() || peerBitfield == null) {
            return Optional.empty();
        }
        for (int piece = peerBitfield.nextSetBit(0); piece >= 0 && piece < pieceManager.getPieceCount();
                piece = peerBitfield.nextSetBit(piece + 1)) {
            if (pieceManager.getPieceState(piece) == PieceState.COMPLETE || !pieceManager.isWanted(piece)) {
                continue;
            }
            List<BlockInfo> missing = pieceManager.getMissingBlocks(piece);
            for (BlockInfo block : missing) {
                List<InetSocketAddress> askedOf = requestTracker.requestersOf(block.pieceIndex(), block.offset());
                if (!askedOf.isEmpty() && askedOf.size() < MAX_REQUESTERS && !askedOf.contains(peer)) {
                    return Optional.of(block);
                }
            }
        }
        return Optional.empty();
    }

    /** Leave endgame (after a recheck the picture of what is missing is new). */
    public void reset() {
        active.set(false);
    }
}
