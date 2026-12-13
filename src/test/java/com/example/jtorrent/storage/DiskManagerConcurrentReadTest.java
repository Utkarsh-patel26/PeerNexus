package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.FileEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Uploads to several peers read blocks of the same file at once: each must get the bytes it asked for. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class DiskManagerConcurrentReadTest {

    private static final int BLOCK = 16384;
    private static final int BLOCKS = 64;

    @TempDir
    Path dir;

    @Test
    void blocksReadByManyThreadsAtOnceAreTheBlocksAskedFor() throws Exception {
        byte[] content = new byte[BLOCK * BLOCKS];
        for (int b = 0; b < BLOCKS; b++) {
            Arrays.fill(content, b * BLOCK, (b + 1) * BLOCK, (byte) b);
        }
        Files.write(dir.resolve("data.bin"), content);
        DiskManager disk = new DiskManager(dir, List.of(new FileEntry("data.bin", content.length)), BLOCK * 4,
                BLOCKS / 4, content.length);
        AtomicInteger wrong = new AtomicInteger();
        List<CompletableFuture<Void>> readers = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            int start = t;
            readers.add(CompletableFuture.runAsync(() -> {
                for (int i = 0; i < 2000; i++) {
                    int block = (start * 7 + i * 13) % BLOCKS;
                    try {
                        byte[] data = disk.readBlock(block / 4, (block % 4) * BLOCK, BLOCK);
                        for (byte x : data) {
                            if (x != (byte) block) {
                                wrong.incrementAndGet();
                                break;
                            }
                        }
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                }
            }, java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()));
        }
        CompletableFuture.allOf(readers.toArray(CompletableFuture[]::new)).get(50, TimeUnit.SECONDS);
        disk.closeForGood();

        assertThat(wrong.get()).as("blocks that came back with another block's bytes").isZero();
    }
}
