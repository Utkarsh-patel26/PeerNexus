package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.FileEntry;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndexedDiskTest {
    @Test
    void concurrentHashAndStreamingReadsKeepIndependentPositions(@TempDir Path dir) throws Exception {
        int length = 16384;
        byte[] data = new byte[length * 16];
        new Random(128).nextBytes(data);
        Files.write(dir.resolve("movie"), data);
        var file = new FileEntry("movie", data.length);
        try (var disk = new DiskManager(dir, java.util.List.of(file), length, 16, data.length);
                var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var tasks = new ArrayList<java.util.concurrent.Future<?>>();
            var start = new java.util.concurrent.CyclicBarrier(4);
            for (int worker = 0; worker < 4; worker++) {
                int id = worker;
                tasks.add(pool.submit(() -> {
                    start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    for (int i = 0; i < 1500; i++) {
                        int piece = (i + id) % 16;
                        int pos = piece * length;
                        if (id < 2) {
                            byte[] expected = Arrays.copyOfRange(data, pos, pos + length);
                            assertThat(disk.pieceDigest(piece, length)).isEqualTo(PieceVerifier.computeSha1(expected));
                        } else {
                            assertThat(disk.readBlock(piece, 101, 100))
                                    .isEqualTo(Arrays.copyOfRange(data, pos + 101, pos + 201));
                        }
                    }
                    return null;
                }));
            }
            for (var task : tasks) {
                task.get(30, java.util.concurrent.TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void randomReadsAndWritesMatchAFlatArrayAcrossEmptyAndNonEmptyFiles(@TempDir Path dir) throws Exception {
        Random random = new Random(2048);
        var files = new ArrayList<FileEntry>();
        int total = 0;
        for (int i = 0; i < 100; i++) {
            int length = i % 5 < 2 ? 0 : random.nextInt(100);
            files.add(new FileEntry("file-" + i, length));
            total += length;
        }
        int piece = 128;
        byte[] flat = new byte[total];
        int count = (total + piece - 1) / piece;
        try (DiskManager disk = new DiskManager(dir, files, piece, count, total, null, 4)) {
            disk.preallocateByIndex(index -> index % 2 == 0);
            assertThat(Files.exists(dir.resolve("file-3"))).isFalse();
            for (int step = 0; step < 300; step++) {
                int pos = random.nextInt(total);
                int size = 1 + random.nextInt(Math.min(piece - pos % piece, total - pos));
                byte[] data = new byte[size];
                random.nextBytes(data);
                System.arraycopy(data, 0, flat, pos, size);
                if (step % 2 == 0) {
                    disk.writeBlock(pos / piece, pos % piece, data);
                } else {
                    disk.writeBlock(pos / piece, pos % piece, ByteBuffer.allocateDirect(size).put(data).flip());
                }
                assertThat(disk.readBlock(pos / piece, pos % piece, size)).isEqualTo(data);
            }
            for (int n = 0; n < count; n++) {
                byte[] expected = Arrays.copyOfRange(flat, n * piece, Math.min(total, (n + 1) * piece));
                assertThat(disk.readPiece(n, expected.length)).isEqualTo(expected);
            }
            // The flat reference contains zeros everywhere. Materialize the same logical length before hashing.
            disk.preallocateByIndex(index -> true);
            for (int n = 0; n < count; n++) {
                byte[] expected = Arrays.copyOfRange(flat, n * piece, Math.min(total, (n + 1) * piece));
                assertThat(disk.pieceDigest(n, expected.length)).isEqualTo(PieceVerifier.computeSha1(expected));
            }
        }
    }
}
