package com.example.jtorrent.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import static org.junit.jupiter.api.Assertions.*;

@DisplayName("DownloadState Tests")
class DownloadStateTest {

    @Test
    void interruptedPublicationKeepsThePreviousRevisionAndRetries(@org.junit.jupiter.api.io.TempDir Path dir)
            throws Exception {
        var state = new DownloadState(new byte[20], "snapshot", 32, 2);
        Path target = dir.resolve(state.getStateFileName());
        state.recordVerifiedPiece(0, 16);
        state.save(target);
        byte[] original = Files.readAllBytes(target);
        state.recordVerifiedPiece(1, 16);
        try {
            Thread.currentThread().interrupt();
            assertThrows(java.io.IOException.class, () -> state.saveIfChanged(target));
        } finally {
            Thread.interrupted();
        }
        assertArrayEquals(original, Files.readAllBytes(target));
        assertEquals(16, DownloadState.load(target).getDownloadedBytes());
        try (var files = Files.list(dir)) {
            assertEquals(java.util.List.of(target), files.toList());
        }
        assertTrue(state.saveIfChanged(target));
        assertTrue(DownloadState.load(target).isComplete());
        assertFalse(state.saveIfChanged(target));
    }

    @Test
    void checkpointPathReplacedByDirectoryIsRejectedEvenWhenUnchanged(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        var state = new DownloadState(new byte[20], "state", 1, 1);
        Path path = dir.resolve("test.state");
        state.save(path);
        Files.delete(path);
        Path unrelated = Files.writeString(Files.createDirectory(path).resolve("keep"), "unrelated");
        var failure = assertThrows(java.io.IOException.class, () -> state.saveIfChanged(path));
        assertTrue(failure.getMessage().contains("regular resume file"));
        assertEquals("unrelated", Files.readString(unrelated));
    }


    @Test
    void unchangedPeriodicSavesAreSkippedAndFailedWritesRetry(@org.junit.jupiter.api.io.TempDir Path folder)
            throws Exception {
        var state = new DownloadState(new byte[20], "fixture", 32768, 2);
        Path target = folder.resolve(state.getStateFileName());
        assertTrue(state.saveIfChanged(target));
        state.setUploadedBytes(0);
        state.setStatus(DownloadState.DownloadStatus.DOWNLOADING);
        assertFalse(state.saveIfChanged(target));

        state.recordVerifiedPiece(1, 16384);
        assertTrue(state.saveIfChanged(target));
        state.recordVerifiedPiece(1, 16384);
        assertFalse(state.saveIfChanged(target));
        state.markPieceMissing(1);
        assertTrue(state.saveIfChanged(target));
        assertFalse(DownloadState.load(target).isPieceComplete(1));

        state.setUploadedBytes(777);
        assertThrows(java.io.IOException.class, () -> state.saveIfChanged(folder.resolve("absent/sub.state")));
        assertTrue(state.saveIfChanged(target));
        assertEquals(777, DownloadState.load(target).getUploadedBytes());
        assertFalse(state.saveIfChanged(target));
        state.setFilePriority(0, 1);
        assertTrue(state.saveIfChanged(target));
        assertEquals(1, DownloadState.load(target).getFilePriority(0));

        java.nio.file.Files.delete(target);
        assertTrue(state.saveIfChanged(target));
        Path other = folder.resolve("copy.state");
        assertTrue(state.saveIfChanged(other));
        assertArrayEquals(java.nio.file.Files.readAllBytes(target), java.nio.file.Files.readAllBytes(other));
    }

    @Test
    void mutableSnapshotsCannotChangeTheSavedPrioritiesOrPartialBlocks() {
        DownloadState state = new DownloadState(new byte[20], "example", 1000, 2);
        int[] supplied = {1, 3};
        state.setFilePriorities(supplied);
        supplied[0] = 3;
        state.getFilePriorities()[1] = 0;
        assertArrayEquals(new int[] {1, 3}, state.getFilePriorities());
        state.markPartialBlock(0, 1);
        state.getPartialBlocks(0).clear();
        assertTrue(state.getPartialBlocks(0).get(1));
        assertNull(state.getPartialBlocks(1));
    }

    @Test
    @DisplayName("Create download state")
    void testCreateDownloadState() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "test.torrent", 1024000, 100);
        assertNotNull(state);
    }

    @Test
    @DisplayName("Mark piece complete")
    void testMarkPieceComplete() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "test.torrent", 1024000, 100);

        state.markPieceComplete(5);
        assertTrue(state.isPieceComplete(5));
    }

    @Test
    @DisplayName("Check piece incomplete")
    void testCheckPieceIncomplete() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "test.torrent", 1024000, 100);

        assertFalse(state.isPieceComplete(10));
    }

    @Test
    @DisplayName("Get completed piece count")
    void testGetCompletedPieceCount() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "test.torrent", 1024000, 100);

        state.markPieceComplete(0);
        state.markPieceComplete(1);
        state.markPieceComplete(2);

        assertEquals(3, state.getCompletedPieceCount());
    }

    @Test
    @DisplayName("Get download progress")
    void testGetProgress() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "test.torrent", 1024000, 10);

        state.markPieceComplete(0);
        state.markPieceComplete(1);
        state.markPieceComplete(2);

        assertEquals(0.3, state.getProgress(), 0.01);
    }

    @Test
    @DisplayName("Initial progress is zero")
    void testInitialProgress() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "test.torrent", 1024000, 100);

        assertEquals(0.0, state.getProgress(), 0.001);
    }

    @Test
    @DisplayName("Complete download progress")
    void testCompleteProgress() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "test.torrent", 1024000, 5);

        for (int i = 0; i < 5; i++) {
            state.markPieceComplete(i);
        }

        assertEquals(1.0, state.getProgress(), 0.001);
    }

    @Test
    @DisplayName("Get torrent name")
    void testGetTorrentName() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "ubuntu.iso", 1024000, 100);

        assertEquals("ubuntu.iso", state.getTorrentName());
    }

    @Test
    @DisplayName("Get total bytes")
    void testGetTotalBytes() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "test.torrent", 2048000, 100);

        assertEquals(2048000, state.getTotalBytes());
    }

    @Test
    @DisplayName("Get piece count")
    void testGetPieceCount() {
        byte[] infoHash = new byte[20];
        DownloadState state = new DownloadState(infoHash, "test.torrent", 1024000, 50);

        assertEquals(50, state.getPieceCount());
    }

    @Test
    void parallelVerificationAndSnapshotsPreserveEachPieceOnce(@org.junit.jupiter.api.io.TempDir Path root)
            throws Exception {
        DownloadState state = new DownloadState(new byte[20], "fixture", 4096, 4096);
        Path checkpoint = root.resolve("test.state");
        state.save(checkpoint);
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(5)) {
            var writes = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int worker = 0; worker < 4; worker++) {
                int start = worker;
                writes.add(workers.submit(() -> {
                    for (int piece = start; piece < 4096; piece += 4) {
                        state.recordVerifiedPiece(piece, 1);
                        state.recordVerifiedPiece(piece, 1);
                    }
                }));
            }
            for (int i = 0; i < 10; i++) {
                state.save(checkpoint);
                DownloadState snapshot = DownloadState.load(checkpoint);
                org.junit.jupiter.api.Assertions.assertEquals(snapshot.getCompletedPieceCount(),
                        snapshot.getDownloadedBytes());
            }
            for (var write : writes) {
                write.get();
            }
        }
        state.save(checkpoint);
        DownloadState saved = DownloadState.load(checkpoint);
        org.junit.jupiter.api.Assertions.assertEquals(4096, saved.getDownloadedBytes());
        org.junit.jupiter.api.Assertions.assertTrue(saved.isComplete());
        try (var entries = java.nio.file.Files.list(root)) {
            org.junit.jupiter.api.Assertions.assertEquals(1, entries.count());
        }
    }
}
