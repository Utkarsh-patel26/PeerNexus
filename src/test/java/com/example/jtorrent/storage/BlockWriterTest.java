package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Received blocks are written behind the network thread, and a block is received only once it is on disk. */
@Timeout(30)
class BlockWriterTest {

    private static final byte[] DATA = new byte[16384];

    @Test
    void aSlowDiskDoesNotHoldUpTheThreadThatHandsBlocksOver() throws Exception {
        CountDownLatch diskMayWrite = new CountDownLatch(1);
        List<Integer> written = Collections.synchronizedList(new ArrayList<>());
        try (BlockWriter writer = new BlockWriter((piece, offset, data, off, len) -> {
            try {
                diskMayWrite.await();
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            written.add(piece);
        }, 1 << 20)) {
            // 10 blocks of 16 KiB all fit in the 1 MiB of room: every submit returns while the disk has written nothing
            for (int piece = 0; piece < 10; piece++) {
                assertThat(writer.submit(piece, 0, DATA, 0, DATA.length, failure -> {
                })).isTrue();
            }

            assertThat(written).as("the disk has not finished a single block").isEmpty();
            assertThat(writer.pendingCount()).isEqualTo(10);
            assertThat(writer.isPending(3, 0)).isTrue();
            diskMayWrite.countDown();
        }
        assertThat(written).as("close writes what was queued, in order").containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9);
    }

    @Test
    void whenTheDiskIsFarBehindTheCallerWaitsInsteadOfFillingMemory() throws Exception {
        CountDownLatch diskMayWrite = new CountDownLatch(1);
        try (BlockWriter writer = new BlockWriter((piece, offset, data, off, len) -> {
            try {
                diskMayWrite.await();
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }, 3 * DATA.length)) {
            for (int piece = 0; piece < 3; piece++) {
                writer.submit(piece, 0, DATA, 0, DATA.length, failure -> {
                });
            }
            CountDownLatch fourthReturned = new CountDownLatch(1);
            Thread caller = Thread.ofVirtual().start(() -> {
                try {
                    writer.submit(3, 0, DATA, 0, DATA.length, failure -> {
                    });
                    fourthReturned.countDown();
                } catch (InterruptedException ignored) {
                    // the test ends it
                }
            });

            assertThat(fourthReturned.await(300, TimeUnit.MILLISECONDS)).as("the queue is full: it waits").isFalse();
            diskMayWrite.countDown();
            assertThat(fourthReturned.await(10, TimeUnit.SECONDS)).as("room again once the disk caught up").isTrue();
            caller.join();
        }
    }

    @Test
    void theCompletionRunsAfterTheWriteNotBefore() throws Exception {
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        try (BlockWriter writer = new BlockWriter((piece, offset, data, off, len) -> order.add("write"), 1 << 20)) {
            writer.submit(0, 0, DATA, 0, DATA.length, failure -> {
                order.add("done:" + (failure == null ? "ok" : "failed"));
                done.countDown();
            });

            assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(order).containsExactly("write", "done:ok");
    }

    @Test
    void aFailedWriteIsReportedAndTheNextBlockIsStillWritten() throws Exception {
        AtomicReference<IOException> first = new AtomicReference<>();
        CountDownLatch both = new CountDownLatch(2);
        List<Integer> written = Collections.synchronizedList(new ArrayList<>());
        try (BlockWriter writer = new BlockWriter((piece, offset, data, off, len) -> {
            if (piece == 0) {
                throw new IOException("disk full");
            }
            written.add(piece);
        }, 1 << 20)) {
            writer.submit(0, 0, DATA, 0, DATA.length, failure -> {
                first.set(failure);
                both.countDown();
            });
            writer.submit(1, 0, DATA, 0, DATA.length, failure -> both.countDown());

            assertThat(both.await(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(first.get()).hasMessage("disk full");
        assertThat(written).containsExactly(1);
    }

    @Test
    void aProducerWaitingForRoomCannotEnqueueBehindTheStopMarker() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Boolean> accepted = new AtomicReference<>();
        List<Integer> completed = new ArrayList<>();
        BlockWriter writer = new BlockWriter((piece, offset, data, off, len) -> {
            started.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }, DATA.length);
        try {
            writer.submit(0, 0, DATA, 0, DATA.length, failure -> completed.add(0));
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            Thread producer = Thread.ofPlatform().start(() -> {
                try {
                    accepted.set(writer.submit(1, 0, java.nio.ByteBuffer.wrap(DATA), failure -> completed.add(1)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            org.awaitility.Awaitility.await().until(() -> producer.getState() == Thread.State.WAITING);
            Thread closer = Thread.ofPlatform().start(writer::close);
            org.awaitility.Awaitility.await().until(() -> closer.getState() == Thread.State.WAITING);
            closer.interrupt();
            release.countDown();
            closer.join();
            producer.join();
            assertThat(accepted.get()).isFalse();
            assertThat(completed).containsExactly(0);
            assertThat(writer.pendingCount()).isZero();
        } finally {
            release.countDown();
            writer.close();
        }
    }

    @Test
    void aClosedWriterTakesNothingMore() throws Exception {
        BlockWriter writer = new BlockWriter((piece, offset, data, off, len) -> {
        }, 1 << 20);
        writer.close();

        assertThat(writer.submit(0, 0, DATA, 0, DATA.length, failure -> {
        })).isFalse();
    }
    @Test
    void aBlockInABufferIsWrittenFromTheBufferAndCountsAsReceivedOnlyAfterwards() throws Exception {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<IOException> failure = new AtomicReference<>();
        BlockWriter.Sink sink = new BlockWriter.Sink() {
            @Override
            public void write(int pieceIndex, int offset, byte[] data, int dataOffset, int length) {
                seen.add("array");
            }

            @Override
            public void write(int pieceIndex, int offset, java.nio.ByteBuffer block) {
                seen.add("buffer " + pieceIndex + ":" + offset + " " + block.remaining() + " " + block.get(0));
            }
        };
        try (BlockWriter writer = new BlockWriter(sink, 1 << 20)) {
            java.nio.ByteBuffer block = java.nio.ByteBuffer.allocateDirect(1000);
            block.put(0, (byte) 77);
            assertThat(writer.submit(3, 16384, block, f -> {
                failure.set(f);
                done.countDown();
            })).isTrue();
            assertThat(writer.isPending(3, 16384) || done.getCount() == 0).isTrue();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(seen).containsExactly("buffer 3:16384 1000 77");
        assertThat(failure.get()).isNull();
    }

    @Test
    void aSinkThatKnowsOnlyArraysGetsACopyOfABufferBlock() throws Exception {
        List<Integer> lengths = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        try (BlockWriter writer = new BlockWriter((piece, offset, data, off, len) -> lengths.add(len), 1 << 20)) {
            writer.submit(0, 0, java.nio.ByteBuffer.allocateDirect(500), f -> done.countDown());
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(lengths).containsExactly(500);
    }

    /** Blocks that wait together and lie side by side cost one write; when that write fails each block is tried alone. */
    @Test
    void neighbouringBlocksAreWrittenTogetherAndEachKeepsItsOwnOutcome() throws Exception {
        for (boolean togetherFails : new boolean[] {false, true}) {
            CountDownLatch go = new CountDownLatch(1);
            CountDownLatch writing = new CountDownLatch(1);
            List<String> writes = Collections.synchronizedList(new ArrayList<>());
            List<String> outcomes = Collections.synchronizedList(new ArrayList<>());
            byte[] disk = new byte[4 * 16384];
            BlockWriter.Sink sink = new BlockWriter.Sink() {
                @Override
                public void write(int piece, int offset, byte[] data, int from, int length) throws IOException {
                    if (piece == 9) {
                        writing.countDown();
                        try {
                            go.await();
                        } catch (InterruptedException e) {
                            throw new IOException(e);
                        }
                        return;
                    }
                    writes.add(offset / 16384 + "+" + length / 16384);
                    if (togetherFails && offset == 16384) {
                        throw new IOException("bad sector");
                    }
                    System.arraycopy(data, from, disk, offset, length);
                }

                @Override
                public void write(int piece, int offset, java.nio.ByteBuffer block) throws IOException {
                    writes.add(offset / 16384 + "+" + block.remaining() / 16384);
                    if (togetherFails) {
                        throw new IOException("bad sector");
                    }
                    block.duplicate().get(disk, offset, block.remaining());
                }
            };
            try (BlockWriter writer = new BlockWriter(sink, 1 << 20)) {
                writer.submit(9, 0, DATA, 0, DATA.length, failure -> { });
                org.awaitility.Awaitility.await().until(() -> writing.getCount() == 0);
                for (int block : new int[] {3, 0, 1}) {
                    byte[] data = new byte[16384];
                    java.util.Arrays.fill(data, (byte) (block + 1));
                    writer.submit(1, block * 16384, data, 0, data.length,
                            failure -> outcomes.add(block + (failure == null ? " ok" : " " + failure.getMessage())));
                }
                go.countDown();
            }
            assertThat(disk[0]).isEqualTo((byte) 1);
            assertThat(disk[3 * 16384]).isEqualTo((byte) 4);
            if (togetherFails) {
                assertThat(writes).containsExactly("0+2", "0+1", "1+1", "3+1");
                assertThat(outcomes).containsExactly("0 ok", "1 bad sector", "3 ok");
            } else {
                assertThat(writes).containsExactly("0+2", "3+1");
                assertThat(outcomes).containsExactly("0 ok", "1 ok", "3 ok");
                assertThat(disk[2 * 16384 - 1]).isEqualTo((byte) 2);
            }
        }
    }
}
