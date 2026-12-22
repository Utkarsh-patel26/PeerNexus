package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.jtorrent.parser.FileEntry;
import java.io.EOFException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A piece is hashed as it is read in chunks: the result is the SHA-1 of the whole piece, however it spans files. */
class PieceDigestTest {

    @TempDir
    Path tempDir;

    private static byte[] pattern(int length, int seed) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) (seed * 31 + i * 7 + (i >> 8));
        }
        return data;
    }

    private static byte[] sha1(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-1").digest(data);
    }

    private static FileEntry file(String name, long length) {
        return new FileEntry(List.of(name), List.of(name.getBytes()), length);
    }

    @Test
    void aPieceLargerThanTheChunkAndSpanningThreeFilesHashesAsAWhole() throws Exception {
        int pieceLength = 700 * 1024; // 2.7 chunks
        List<FileEntry> files = List.of(file("a.bin", 300 * 1024), file("b.bin", 100), file("c.bin", 2 * pieceLength));
        long total = 300 * 1024 + 100 + 2 * pieceLength;
        int pieces = (int) ((total + pieceLength - 1) / pieceLength);
        byte[] whole = pattern((int) total, 3);
        try (DiskManager disk = new DiskManager(tempDir, files, pieceLength, pieces, total, null)) {
            for (int piece = 0; piece < pieces; piece++) {
                int from = piece * pieceLength;
                int length = (int) Math.min(pieceLength, total - from);
                disk.writeBlock(piece, 0, java.util.Arrays.copyOfRange(whole, from, from + length));
            }
            for (int piece = 0; piece < pieces; piece++) {
                int from = piece * pieceLength;
                int length = (int) Math.min(pieceLength, total - from);
                byte[] expected = sha1(java.util.Arrays.copyOfRange(whole, from, from + length));
                assertThat(disk.pieceDigest(piece, length)).as("piece " + piece).isEqualTo(expected);
                assertThat(disk.pieceDigest(piece, length)).isEqualTo(sha1(disk.readPiece(piece, length)));
            }
        }
    }

    @Test
    void streamingPadsUnwrittenBytesButVerificationRequiresTheFullPayload() throws Exception {
        int pieceLength = 300 * 1024;
        List<FileEntry> files = List.of(file("only.bin", pieceLength));
        byte[] zeros = new byte[pieceLength];
        try (DiskManager disk = new DiskManager(tempDir, files, pieceLength, 1, pieceLength, new DiskCache(2))) {
            disk.writeBlock(0, 0, new byte[256 * 1024]);
            assertThat(disk.readPiece(0, pieceLength)).isEqualTo(zeros);
            assertThatThrownBy(() -> disk.pieceDigest(0, pieceLength)).isInstanceOf(EOFException.class);

            disk.writeBlock(0, 256 * 1024, new byte[44 * 1024]);
            assertThat(disk.pieceDigest(0, pieceLength)).isEqualTo(sha1(zeros));
        }
    }

    @Test
    void severalThreadsHashAtTheSameTimeWithoutSharingABuffer() throws Exception {
        int pieceLength = 600 * 1024;
        int pieces = 8;
        long total = (long) pieceLength * pieces;
        byte[] whole = pattern((int) total, 9);
        try (DiskManager disk = new DiskManager(tempDir, List.of(file("big.bin", total)), pieceLength, pieces, total, null)) {
            for (int piece = 0; piece < pieces; piece++) {
                disk.writeBlock(piece, 0, java.util.Arrays.copyOfRange(whole, piece * pieceLength, (piece + 1) * pieceLength));
            }
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
            try {
                List<java.util.concurrent.Future<Boolean>> results = new java.util.ArrayList<>();
                for (int piece = 0; piece < pieces; piece++) {
                    int p = piece;
                    results.add(pool.submit(() -> {
                        for (int round = 0; round < 20; round++) {
                            byte[] expected = sha1(java.util.Arrays.copyOfRange(whole, p * pieceLength, (p + 1) * pieceLength));
                            if (!java.util.Arrays.equals(disk.pieceDigest(p, pieceLength), expected)) {
                                return false;
                            }
                        }
                        return true;
                    }));
                }
                for (java.util.concurrent.Future<Boolean> result : results) {
                    assertThat(result.get(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
