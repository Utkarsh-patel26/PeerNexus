package com.example.jtorrent.core;

import java.net.InetSocketAddress;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Runs independent discovery sources concurrently and publishes each new peer as it arrives.
 */
final class PeerDiscovery {

    static final int MAX_WORKERS = 8;
    static final int MAX_RESULTS = 4096;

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
     * Ask sources in parallel with a fixed bound on outstanding network operations.
     *
     * @param sources the sources
     * @param onPeers called with the peers of each source as it answers (one call at a time, never with an empty list)
     * @param observer told about each source's progress, or null
     * @param timeoutMillis shared deadline, after which unfinished work is interrupted and results are ignored
     * @return every peer found by the sources that answered in time, in the order they arrived
     */
    static Set<InetSocketAddress> run(List<Source> sources, Consumer<Collection<InetSocketAddress>> onPeers,
            Observer observer, long timeoutMillis) {
        if (sources.isEmpty()) {
            return Set.of();
        }
        class Results {
            final Set<InetSocketAddress> all = new LinkedHashSet<>();
            final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
            volatile boolean closed;

            void add(Collection<InetSocketAddress> batch) {
                // Keep delivery ordered without pinning a virtual worker if the recipient waits on logging or a lock.
                lock.lock();
                try {
                    if (closed || batch.isEmpty()) {
                        return;
                    }
                    var fresh = new java.util.ArrayList<InetSocketAddress>();
                    for (var peer : batch) {
                        if (all.size() >= MAX_RESULTS) {
                            break;
                        }
                        if (all.add(peer)) {
                            fresh.add(peer);
                        }
                    }
                    if (!fresh.isEmpty()) {
                        onPeers.accept(fresh);
                    }
                } finally {
                    lock.unlock();
                }
            }
        }
        var results = new Results();
        int workers = Math.min(sources.size(), MAX_WORKERS);
        CountDownLatch done = new CountDownLatch(workers);
        AtomicInteger next = new AtomicInteger();
        var threads = new Thread[workers];
        for (int i = 0; i < workers; i++) {
            threads[i] = Thread.ofVirtual().name("discover-" + i).start(() -> {
                try {
                    while (!results.closed && !Thread.currentThread().isInterrupted()) {
                        int index = next.getAndIncrement();
                        if (index >= sources.size()) {
                            break;
                        }
                        Source source = sources.get(index);
                        try {
                            if (observer != null) {
                                observer.asked(source.name());
                            }
                            Collection<InetSocketAddress> found = source.find(early -> {
                                if (observer != null && !early.isEmpty()) {
                                    observer.streamed(source.name(), early.size());
                                }
                                results.add(early);
                            });
                            if (observer != null) {
                                observer.answered(source.name(), found.size());
                            }
                            results.add(found);
                        } catch (Exception e) {
                            if (observer != null) {
                                observer.failed(source.name(), e);
                            }
                        }
                    }
                } finally {
                    done.countDown();
                }
            });
        }
        try {
            done.await(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            results.lock.lock();
            try {
                results.closed = true;
            } finally {
                results.lock.unlock();
            }
            if (done.getCount() > 0) {
                for (Thread thread : threads) {
                    thread.interrupt();
                }
            }
        }
        return results.all;
    }
}
