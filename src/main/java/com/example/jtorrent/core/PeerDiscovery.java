package com.example.jtorrent.core;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Asks every place that can name peers (each tracker, the DHT) at the same time and hands the peers on as each one
 * answers, so a download starts with the first answer instead of after the slowest. A source that fails or hangs costs
 * nothing but its own answer.
 */
final class PeerDiscovery {

    /** One place to ask. */
    interface Source {
        /** A name for logs and the timeline. */
        String name();

        /**
         * Ask. Blocks until the answer is in; may throw.
         *
         * @return the peers
         * @throws Exception when the source could not be asked
         */
        Collection<InetSocketAddress> find() throws Exception;

        /**
         * Ask, passing peers on as they are found (a source that finds them over time, like a DHT lookup).
         *
         * @param early receives peers before {@link #find} would return
         * @return all the peers
         * @throws Exception when the source could not be asked
         */
        default Collection<InetSocketAddress> find(Consumer<Collection<InetSocketAddress>> early) throws Exception {
            return find();
        }
    }

    /** What happened to one source, for logs. */
    interface Observer {
        void asked(String source);

        void answered(String source, int peers);

        void failed(String source, Exception reason);

        /** A source passed peers on before it had finished. */
        default void streamed(String source, int peers) {
        }
    }

    private PeerDiscovery() {
    }

    /**
     * Ask all sources at once.
     *
     * @param sources the sources
     * @param onPeers called with the peers of each source as it answers (one call at a time, never with an empty list)
     * @param observer told about each source's progress, or null
     * @param timeoutMillis how long to wait for slow sources in all; those still waiting then are left to finish alone
     * @return every peer found by the sources that answered in time, in the order they arrived
     */
    static Set<InetSocketAddress> run(List<Source> sources, Consumer<Collection<InetSocketAddress>> onPeers,
            Observer observer, long timeoutMillis) {
        Set<InetSocketAddress> all = new LinkedHashSet<>();
        Object lock = new Object();
        CountDownLatch done = new CountDownLatch(sources.size());
        List<Thread> threads = new ArrayList<>();
        for (Source source : sources) {
            threads.add(Thread.ofVirtual().name("discover-" + source.name()).start(() -> {
                try {
                    if (observer != null) {
                        observer.asked(source.name());
                    }
                    Collection<InetSocketAddress> found = source.find(early -> {
                        if (early.isEmpty()) {
                            return;
                        }
                        if (observer != null) {
                            observer.streamed(source.name(), early.size());
                        }
                        synchronized (lock) {
                            all.addAll(early);
                            onPeers.accept(List.copyOf(early));
                        }
                    });
                    if (observer != null) {
                        observer.answered(source.name(), found.size());
                    }
                    if (!found.isEmpty()) {
                        synchronized (lock) {
                            all.addAll(found);
                            onPeers.accept(List.copyOf(found));
                        }
                    }
                } catch (Exception e) {
                    if (observer != null) {
                        observer.failed(source.name(), e);
                    }
                } finally {
                    done.countDown();
                }
            }));
        }
        try {
            done.await(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            threads.forEach(Thread::interrupt);
        }
        synchronized (lock) {
            return new LinkedHashSet<>(all);
        }
    }
}
