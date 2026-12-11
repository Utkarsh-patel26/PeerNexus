package com.example.jtorrent.core;

import com.example.jtorrent.logging.Logger;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Keeps peer connections honest. A connection we have sent nothing on for two minutes gets a keep-alive (BEP 3), so the
 * peer does not drop us; a connection the peer has sent nothing on for longer than the configured timeout is dropped, and
 * the session then asks other peers for the blocks that were outstanding on it. The session calls {@link #tick} from its
 * periodic runner; the clock is injected.
 */
public class KeepAliveManager {

    private static final Logger logger = Logger.getLogger(KeepAliveManager.class);

    /** BEP 3: peers drop connections that are quiet for about two minutes, so send a keep-alive after that long. */
    public static final long KEEP_ALIVE_AFTER_MS = 120_000;

    /** A peer connection as the keep-alive policy sees it. */
    public interface Link {
        InetSocketAddress address();

        /** When we last sent anything on the connection (clock milliseconds). */
        long lastSentAt();

        /** When the peer last sent anything on the connection (clock milliseconds). */
        long lastReceivedAt();

        void sendKeepAlive() throws IOException;

        /** Close the connection and return its outstanding block requests to the pool. */
        void drop();
    }

    /**
     * What one round did.
     *
     * @param keptAlive peers sent a keep-alive
     * @param dropped peers disconnected
     */
    public record Round(List<InetSocketAddress> keptAlive, List<InetSocketAddress> dropped) {
    }

    private final LongSupplier clock;
    private final long keepAliveAfterMs;
    private final long silentTimeoutMs;

    /**
     * Create the policy.
     *
     * @param clock millisecond time source
     * @param keepAliveAfterMs send a keep-alive when nothing was sent for this long
     * @param silentTimeoutMs drop a peer that sent nothing for longer than this
     */
    public KeepAliveManager(LongSupplier clock, long keepAliveAfterMs, long silentTimeoutMs) {
        this.clock = clock;
        this.keepAliveAfterMs = keepAliveAfterMs;
        this.silentTimeoutMs = silentTimeoutMs;
    }

    /**
     * Run one round over the connections.
     *
     * @param links the live connections
     * @return what was done
     */
    public Round tick(Collection<? extends Link> links) {
        long now = clock.getAsLong();
        List<InetSocketAddress> keptAlive = new ArrayList<>();
        List<InetSocketAddress> dropped = new ArrayList<>();
        for (Link link : links) {
            if (now - link.lastReceivedAt() > silentTimeoutMs) {
                logger.info("Dropping %s: nothing received for %d s", link.address(),
                        (now - link.lastReceivedAt()) / 1000);
                link.drop();
                dropped.add(link.address());
            } else if (now - link.lastSentAt() >= keepAliveAfterMs) {
                try {
                    link.sendKeepAlive();
                    keptAlive.add(link.address());
                } catch (IOException e) {
                    logger.info("Dropping %s: keep-alive could not be sent (%s)", link.address(), e.getMessage());
                    link.drop();
                    dropped.add(link.address());
                }
            }
        }
        return new Round(keptAlive, dropped);
    }
}
