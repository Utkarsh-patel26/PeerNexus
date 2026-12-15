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
    void aClosedWriterTakesNothingMore() throws Exception {
        BlockWriter writer = new BlockWriter((piece, offset, data, off, len) -> {
        }, 1 << 20);
        writer.close();

        assertThat(writer.submit(0, 0, DATA, 0, DATA.length, failure -> {
        })).isFalse();
    }
}
