package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.parser.FileEntry;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Blocks are written from a buffer and pieces hashed from one, over files, with the same bytes as the array paths. */
class DiskManagerDirectTest {

    @TempDir
    Path tempDir;

    private static FileEntry file(String name, long length) {
        return new FileEntry(List.of(name), List.of(name.getBytes()), length);
    }

    private static byte[] pattern(int length, int seed) {
        byte[] data = new byte[length];
        new java.util.Random(seed).nextBytes(data);
        return data;
    }

    private static ByteBuffer direct(byte[] data) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(data.length);
        buffer.put(data).flip();
        return buffer;
    }

    @Test
    void aBlockFromABufferLandsAcrossFilesWhereAnArrayWouldPutIt() throws Exception {
        int pieceLength = 64 * 1024;
        List<FileEntry> files = List.of(file("a.bin", 40_000), file("b.bin", 100), file("c.bin", 90_000));
        long total = 130_100;
        byte[] whole = pattern((int) total, 1);
        try (DiskManager disk = new DiskManager(tempDir, files, pieceLength, 2, total, null)) {
            // blocks of 16 KiB, the first of the second piece spans a.bin and b.bin and c.bin's start
            for (int from = 0; from < total; from += 16384) {
                int length = (int) Math.min(16384, total - from);
                ByteBuffer block = direct(Arrays.copyOfRange(whole, from, from + length));
                disk.writeBlock(from / pieceLength, from % pieceLength, block);
                assertThat(block.position()).as("the buffer's position is not moved").isZero();
            }
            for (int piece = 0; piece < 2; piece++) {
                int from = piece * pieceLength;
                int length = (int) Math.min(pieceLength, total - from);
                assertThat(disk.readPiece(piece, length)).isEqualTo(Arrays.copyOfRange(whole, from, from + length));
                assertThat(disk.pieceDigest(piece, length))
                    .isEqualTo(MessageDigest.getInstance("SHA-1").digest(Arrays.copyOfRange(whole, from, from + length)));
            }
        }
    }

    @Test
    void aSliceOfALargerBufferIsWrittenAsItIs() throws Exception {
        List<FileEntry> files = List.of(file("only.bin", 32768));
        byte[] data = pattern(32768, 2);
        ByteBuffer big = direct(data);
        big.position(16384).limit(32768);
        try (DiskManager disk = new DiskManager(tempDir, files, 32768, 1, 32768, null)) {
            disk.writeBlock(0, 16384, big.slice());
            assertThat(disk.readBlock(0, 16384, 16384)).isEqualTo(Arrays.copyOfRange(data, 16384, 32768));
            assertThat(disk.readBlock(0, 0, 16384)).containsOnly((byte) 0);
        }
    }

    @Test
    void aThreadInterruptedInAChannelOperationDoesNotBreakTheFileForTheOthers() throws Exception {
        List<FileEntry> files = List.of(file("only.bin", 65536));
        byte[] data = pattern(65536, 4);
        try (DiskManager disk = new DiskManager(tempDir, files, 65536, 1, 65536, null)) {
            disk.writeBlock(0, 0, direct(Arrays.copyOfRange(data, 0, 16384)));
            Thread.currentThread().interrupt(); // a write now closes the file's channel, as an interrupted worker's would
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> disk.writeBlock(0, 16384, direct(Arrays.copyOfRange(data, 16384, 32768))))
                .isInstanceOf(ClosedChannelException.class);
            assertThat(Thread.interrupted()).isTrue();

            // the next operation opens the file again, and what was written before is still there
            disk.writeBlock(0, 16384, direct(Arrays.copyOfRange(data, 16384, 65536 - 16384)));
            disk.writeBlock(0, 49152, direct(Arrays.copyOfRange(data, 49152, 65536)));
            assertThat(disk.readPiece(0, 65536)).isEqualTo(data);
            assertThat(disk.pieceDigest(0, 65536)).isEqualTo(MessageDigest.getInstance("SHA-1").digest(data));
        }
    }
}
