package com.example.jtorrent.core;

/**
 * How long a download stays with one peer. A peer that delivers is never left. One that was asked and gives nothing is
 * left soon. One that was not asked for anything (it makes us wait our turn, or has nothing we lack yet) costs almost
 * nothing to keep, so it is left only when somebody else could use the place, or after a long time.
 *
 * <p>Used by the thread that receives from the peer. Times are in milliseconds, from any one clock.
 */
final class PeerTurn {
    /** Silence allowed to a peer that has delivered before, and to one that never has. */
    static final long QUIET_MS = 30_000;
    static final long FIRST_BLOCK_MS = 60_000;
    /** The longest wait for a peer that we are not asking for anything. */
    static final long PATIENCE_MS = 600_000;
    private static final long WORTH_A_LOOK_MS = 1_000;

    private long lastBlock;
    private long notAskedUntil;
    private boolean delivered;

    PeerTurn(long now) {
        lastBlock = now;
        notAskedUntil = now;
    }

    void blockArrived(long now) {
        lastBlock = now;
        delivered = true;
    }

    /** Whether nothing came for a moment, so that {@link #over} has something to decide; cheap enough for every block. */
    boolean quiet(long now) {
        return now - lastBlock > WORTH_A_LOOK_MS;
    }

    /**
     * Whether to leave the peer now. Call it every few seconds while the peer is quiet.
     *
     * @param asked requests to this peer are waiting for an answer
     * @param givenUp the scheduler asks this peer for nothing any more, because it failed too often
     * @param othersWaiting somebody else could use the place
     */
    boolean over(long now, boolean asked, boolean givenUp, boolean othersWaiting) {
        long limit = delivered ? QUIET_MS : FIRST_BLOCK_MS;
        long quiet = now - lastBlock;
        if (asked) {
            return now - Math.max(lastBlock, notAskedUntil) > limit;
        }
        notAskedUntil = now;
        return quiet > limit && (givenUp || othersWaiting) || quiet > PATIENCE_MS;
    }
}
