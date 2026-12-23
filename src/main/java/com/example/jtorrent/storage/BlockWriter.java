package com.example.jtorrent.storage;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;

/**
 * Writes received blocks to disk on a thread of its own, so the thread that reads from the network does not wait for
 * the disk. The network thread hands a block over and goes on reading; it only waits when so many bytes are queued that
 * the disk is clearly behind, which is the pressure that slows a download to what the disk can take instead of filling
 * memory.
 *
 * <p>A block counts as received only when its write has finished: the completion callback runs after the write, on the
 * writer thread, and that is where the caller marks the block and checks the piece. So a piece is never complete before
 * its bytes have been written.
 */
public final class BlockWriter implements AutoCloseable {

    /** Where blocks go. */
    @FunctionalInterface
    public interface Sink {
        void write(int pieceIndex, int offset, byte[] data, int dataOffset, int length) throws IOException;

        /**
         * Write a block that sits in a buffer (from its position to its limit). The default copies it into an array; a
         * sink that can write from the buffer itself overrides it.
         */
        default void write(int pieceIndex, int offset, java.nio.ByteBuffer block) throws IOException {
            byte[] copy = new byte[block.remaining()];
            block.duplicate().get(copy);
            write(pieceIndex, offset, copy, 0, copy.length);
        }
    }

    /** What to do when the write is over. */
    @FunctionalInterface
    public interface Completion {
        /**
         * @param failure why the write failed, or null if the block is on disk
         */
        void written(IOException failure);
    }

    private record Job(int piece, int offset, byte[] data, int dataOffset, int length, java.nio.ByteBuffer buffer,
            Completion done) {
    }

    private static final Job STOP = new Job(-1, 0, null, 0, 0, null, null);

    private final Sink sink;
    private final int maxQueuedBytes;
    private final Semaphore room;
    private final LinkedBlockingQueue<Job> queue = new LinkedBlockingQueue<>();
    private final Set<Long> pending = ConcurrentHashMap.newKeySet();
    private final Thread thread;
    private boolean started;
    private volatile boolean closed;
    private final java.util.concurrent.atomic.AtomicInteger callbackFailures = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Start a writer.
     *
     * @param sink where the blocks go
     * @param maxQueuedBytes how many bytes may wait before {@link #submit} makes the caller wait
     */
    public BlockWriter(Sink sink, int maxQueuedBytes) {
        this.sink = sink;
        this.maxQueuedBytes = Math.max(1, maxQueuedBytes);
        this.room = new Semaphore(this.maxQueuedBytes);
        this.thread = new Thread(this::run, "block-writer");
        this.thread.setDaemon(true);
    }

    private static long key(int piece, int offset) {
        return ((long) piece << 32) | (offset & 0xFFFFFFFFL);
    }

    /**
     * Queue a block for writing. Returns at once unless the queue is full.
     *
     * @param data array holding the block (not copied: do not change it until {@code done} runs)
     * @param done called after the write, on the writer thread
     * @return false if closed or already pending (the block was not queued)
     * @throws InterruptedException if interrupted while waiting for room
     */
    public boolean submit(int piece, int offset, byte[] data, int dataOffset, int length, Completion done)
            throws InterruptedException {
        return enqueue(new Job(piece, offset, data, dataOffset, length, null, done));
    }

    /**
     * Queue a block that sits in a buffer, to be written from that buffer.
     *
     * @param block the block from its position to its limit (not copied: do not change it until {@code done} runs)
     * @param done called after the write, on the writer thread
     * @return false if closed or already pending (the block was not queued)
     * @throws InterruptedException if interrupted while waiting for room
     */
    public boolean submit(int piece, int offset, java.nio.ByteBuffer block, Completion done) throws InterruptedException {
        return enqueue(new Job(piece, offset, null, 0, block.remaining(), block, done));
    }

    private boolean enqueue(Job job) throws InterruptedException {
        if (closed) {
            return false;
        }
        int permits = Math.min(Math.max(job.length, 1), maxQueuedBytes);
        room.acquire(permits);
        // Only the final handoff is serialized with STOP. Never hold this monitor while waiting for disk.
        synchronized (this) {
            if (closed || !pending.add(key(job.piece, job.offset))) {
                room.release(permits);
                return false;
            }
            queue.add(job);
            if (!started) {
                started = true;
                thread.start();
            }
            return true;
        }
    }

    /**
     * Whether a block has been handed over and not written yet.
     *
     * @param piece piece index
     * @param offset offset within the piece
     * @return true while it is waiting or being written
     */
    public boolean isPending(int piece, int offset) {
        return pending.contains(key(piece, offset));
    }

    /**
     * Blocks waiting or being written.
     *
     * @return count
     */
    public int pendingCount() {
        return pending.size();
    }

    /**
     * Completions that threw (a bug in the caller; the writer went on).
     *
     * @return count
     */
    public int callbackFailures() {
        return callbackFailures.get();
    }

    private static final int MAX_BATCH = 128;
    /** Neighbouring blocks go to the disk in one write of up to this size. */
    private static final int RUN_BYTES = 256 * 1024;
    // shared by all torrents; at most as many as there are writers busy at one time, and only a few are kept
    private static final java.util.concurrent.ArrayBlockingQueue<java.nio.ByteBuffer> RUN_BUFFERS =
            new java.util.concurrent.ArrayBlockingQueue<>(4);

    private static boolean follows(Job before, Job next) {
        return before.piece == next.piece && before.offset + before.length == next.offset;
    }

    /** Write neighbouring blocks at once. @return false when that failed and nothing may be taken as written */
    private boolean writeTogether(List<Job> run) {
        java.nio.ByteBuffer all = RUN_BUFFERS.poll();
        try {
            if (all == null) {
                all = java.nio.ByteBuffer.allocateDirect(RUN_BYTES);
            }
            all.clear();
            for (Job job : run) {
                if (job.buffer != null) {
                    all.put(job.buffer.duplicate());
                } else {
                    all.put(job.data, job.dataOffset, job.length);
                }
            }
            sink.write(run.get(0).piece, run.get(0).offset, all.flip());
            return true;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return false;
        } finally {
            if (all != null) {
                RUN_BUFFERS.offer(all);
            }
        }
    }

    private IOException write(Job job) {
        try {
            if (job.buffer != null) {
                sink.write(job.piece, job.offset, job.buffer);
            } else {
                sink.write(job.piece, job.offset, job.data, job.dataOffset, job.length);
            }
            return null;
        } catch (IOException e) {
            return e;
        } catch (RuntimeException e) {
            return new IOException(e);
        }
    }

    private void finish(Job job, IOException failure) {
        pending.remove(key(job.piece, job.offset));
        room.release(Math.min(Math.max(job.length, 1), maxQueuedBytes));
        try {
            job.done.written(failure);
        } catch (RuntimeException e) {
            // a callback that fails must not stop the writing of the other blocks
            callbackFailures.incrementAndGet();
        }
    }

    private void run() {
        try {
            java.util.ArrayList<Job> batch = new java.util.ArrayList<>(MAX_BATCH);
            while (true) {
                batch.clear();
                batch.add(queue.take());
                queue.drainTo(batch, MAX_BATCH - 1);
                // nothing is ever queued after it; by reference, as comparing records is slow in the native engine
                boolean stop = batch.getLast() == STOP;
                if (stop) {
                    batch.removeLast();
                }
                if (batch.size() > 1) {
                    batch.sort(java.util.Comparator.comparingInt(Job::piece).thenComparingInt(Job::offset));
                }
                for (int from = 0; from < batch.size();) {
                    int to = from + 1;
                    long bytes = batch.get(from).length;
                    while (to < batch.size() && follows(batch.get(to - 1), batch.get(to))
                            && bytes + batch.get(to).length <= RUN_BYTES) {
                        bytes += batch.get(to++).length;
                    }
                    List<Job> run = batch.subList(from, to);
                    if (run.size() == 1 || !writeTogether(run)) {
                        run.forEach(job -> finish(job, write(job))); // one by one, so that each block has its own outcome
                    } else {
                        run.forEach(job -> finish(job, null));
                    }
                    from = to;
                }
                if (stop) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Write everything that is queued, then stop. Blocks until the queue is empty. */
    @Override
    public void close() {
        synchronized (this) {
            if (!closed) {
                closed = true;
                if (started) {
                    queue.add(STOP);
                }
            }
        }
        if (thread == Thread.currentThread()) {
            return;
        }
        boolean interrupted = false;
        while (thread.isAlive()) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
