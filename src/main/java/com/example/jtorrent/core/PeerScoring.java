package com.example.jtorrent.core;

import com.example.jtorrent.logging.Logger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Behaviour score of remote peers, kept per IP address (a peer that reconnects from another port is the same peer).
 * Corrupt pieces cost the most; a peer that has sent {@code maxCorruptPieces} of them is handed to the ban handler.
 */
public class PeerScoring {

    private static final Logger logger = Logger.getLogger(PeerScoring.class);

    /** Score of a peer not seen before. */
    public static final int INITIAL_SCORE = 100;
    private static final int MAX_SCORE = 150;
    private static final int DEPRIORITIZE_THRESHOLD = 30;
    private static final int PENALTY_HASH_FAIL = 50;
    private static final int PENALTY_INVALID_MESSAGE = 20;
    private static final int PENALTY_TIMEOUT = 10;
    private static final int PENALTY_PROTOCOL_VIOLATION = 30;
    private static final int REWARD_GOOD_PIECE = 5;

    private final Map<InetAddress, Score> scores = new ConcurrentHashMap<>();
    private final int maxCorruptPieces;
    private final Consumer<InetAddress> banHandler;

    /**
     * Create a scoring table.
     *
     * @param maxCorruptPieces corrupt pieces from one IP that cause a ban (at least 1)
     * @param banHandler called once with the IP when the limit is reached (it bans and disconnects)
     */
    public PeerScoring(int maxCorruptPieces, Consumer<InetAddress> banHandler) {
        this.maxCorruptPieces = Math.max(1, maxCorruptPieces);
        this.banHandler = banHandler;
    }

    private Score score(InetSocketAddress peer) {
        return scores.computeIfAbsent(peer.getAddress(), k -> new Score());
    }

    /**
     * A piece this peer contributed to failed verification.
     *
     * @param peer the peer
     * @param pieceIndex the failed piece
     */
    public void recordHashFailure(InetSocketAddress peer, int pieceIndex) {
        Score score = score(peer);
        int failures = score.hashFailures.incrementAndGet(); // the value this call made: other threads add theirs
        score.adjust(-PENALTY_HASH_FAIL);
        logger.warn("Peer %s sent corrupt data for piece %d (%d corrupt pieces, score %d)", peer, pieceIndex,
            failures, score.get());
        if (failures == maxCorruptPieces) {
            logger.warn("Banning %s after %d corrupt pieces", peer.getAddress(), maxCorruptPieces);
            banHandler.accept(peer.getAddress());
        }
    }

    /**
     * An invalid message.
     *
     * @param peer the peer
     * @param reason what was wrong
     */
    public void recordInvalidMessage(InetSocketAddress peer, String reason) {
        score(peer).adjust(-PENALTY_INVALID_MESSAGE);
        logger.warn("Peer %s invalid message: %s", peer, reason);
    }

    /**
     * A request that timed out.
     *
     * @param peer the peer
     */
    public void recordTimeout(InetSocketAddress peer) {
        score(peer).adjust(-PENALTY_TIMEOUT);
    }

    /**
     * A protocol violation.
     *
     * @param peer the peer
     * @param violation what was wrong
     */
    public void recordProtocolViolation(InetSocketAddress peer, String violation) {
        score(peer).adjust(-PENALTY_PROTOCOL_VIOLATION);
        logger.warn("Peer %s protocol violation: %s", peer, violation);
    }

    /**
     * A verified piece the peer contributed to.
     *
     * @param peer the peer
     */
    public void rewardGoodPiece(InetSocketAddress peer) {
        score(peer).adjust(REWARD_GOOD_PIECE);
    }

    /**
     * Whether the peer has fallen into the penalty zone.
     *
     * @param peer the peer
     * @return true if it should be served last and evicted first
     */
    public boolean shouldDeprioritize(InetSocketAddress peer) {
        Score score = scores.get(peer.getAddress());
        return score != null && score.get() <= DEPRIORITIZE_THRESHOLD;
    }

    /**
     * The peer's score.
     *
     * @param peer the peer
     * @return 0-150, 100 for a peer not seen before
     */
    public int getPeerScore(InetSocketAddress peer) {
        Score score = scores.get(peer.getAddress());
        return score != null ? score.get() : INITIAL_SCORE;
    }

    /**
     * Corrupt pieces blamed on the peer's IP.
     *
     * @param peer the peer
     * @return count
     */
    public int getHashFailures(InetSocketAddress peer) {
        Score score = scores.get(peer.getAddress());
        return score != null ? score.hashFailures.get() : 0;
    }

    /**
     * Forget a peer.
     *
     * @param peer the peer
     */
    public void removePeer(InetSocketAddress peer) {
        scores.remove(peer.getAddress());
    }

    /**
     * Summary for diagnostics.
     *
     * @return statistics
     */
    public Map<String, Object> getStatistics() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("trackedPeers", scores.size());
        stats.put("totalHashFailures", scores.values().stream().mapToInt(s -> s.hashFailures.get()).sum());
        return stats;
    }

    private final class Score {
        private final AtomicInteger value = new AtomicInteger(INITIAL_SCORE);
        private final AtomicInteger hashFailures = new AtomicInteger();

        int get() {
            return value.get();
        }

        void adjust(int delta) {
            value.updateAndGet(current -> Math.max(0, Math.min(MAX_SCORE, current + delta)));
        }
    }
}
