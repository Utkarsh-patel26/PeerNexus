package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.FileEntry;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A torrent of thousands of files must not hold thousands of file handles: a system allows a few hundred (256 on macOS
 * by default, 1024 on Linux), and the whole process shares them with its sockets. At most the limit are open, the least
 * recently used is the one closed, and a file that is being read or written is never closed under its user.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class DiskManagerOpenFilesTest {

    private static final int FILES = 300;
    private static final int FILE_LENGTH = 100;

    @TempDir
    Path tempDir;

    private List<FileEntry> files() {
        List<FileEntry> files = new ArrayList<>();
        for (int i = 0; i < FILES; i++) {
            String name = "f" + i + ".bin";
            files.add(new FileEntry(List.of("set", name), List.of("set".getBytes(), name.getBytes()), FILE_LENGTH));
        }
        return files;
    }

    private static byte[] pattern(int length, int seed) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) (seed + i * 7);
        }
        return data;
    }

    @Test
    void neverMoreThanTheLimitAreOpenAndEveryByteStillComesBack() throws Exception {
        int pieceLength = 1000; // ten files to a piece
        int pieces = FILES * FILE_LENGTH / pieceLength;
        try (DiskManager disk = new DiskManager(tempDir, files(), pieceLength, pieces, (long) FILES * FILE_LENGTH, null, 16)) {
            for (int piece = 0; piece < pieces; piece++) {
                disk.writeBlock(piece, 0, pattern(pieceLength, piece));
                assertThat(disk.openFileCount()).isLessThanOrEqualTo(16);
            }
            for (int piece = 0; piece < pieces; piece++) {
                assertThat(disk.readPiece(piece, pieceLength)).isEqualTo(pattern(pieceLength, piece));
                assertThat(disk.openFileCount()).isLessThanOrEqualTo(16);
            }
        }
    }

    @Test
    void readersOnManyThreadsAtOnceAreNotCutOffByAFileBeingClosed() throws Exception {
        int pieceLength = 1000;
        int pieces = FILES * FILE_LENGTH / pieceLength;
        try (DiskManager disk = new DiskManager(tempDir, files(), pieceLength, pieces, (long) FILES * FILE_LENGTH, null, 4)) {
            for (int piece = 0; piece < pieces; piece++) {
                disk.writeBlock(piece, 0, pattern(pieceLength, piece));
            }
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Future<Boolean>> results = new ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    int worker = t;
                    results.add(pool.submit(() -> {
                        for (int round = 0; round < 200; round++) {
                            int piece = (worker * 7 + round * 3) % pieces;
                            if (!java.util.Arrays.equals(disk.readPiece(piece, pieceLength), pattern(pieceLength, piece))) {
                                return false;
                            }
                        }
                        return true;
                    }));
                }
                for (Future<Boolean> result : results) {
                    assertThat(result.get(40, TimeUnit.SECONDS)).isTrue();
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
