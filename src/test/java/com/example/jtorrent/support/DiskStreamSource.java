package com.example.jtorrent.support;

import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.storage.DiskManager;
import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceState;
import com.example.jtorrent.streaming.StreamSource;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A download that finishes piece by piece under the test's control: a real {@link DiskManager} and
 * {@link PieceManager}, with the bytes of a piece appearing on disk only when the test completes it.
 */
public final class DiskStreamSource implements StreamSource, AutoCloseable {

    private final TorrentFixture fixture;
    private final DiskManager disk;
    private final PieceManager pieces;
    private final AtomicReference<BitSet> priority = new AtomicReference<>(new BitSet());
    private final CountDownLatch waiterRegistered = new CountDownLatch(1);

    public DiskStreamSource(TorrentFixture fixture, Path dir) throws IOException {
        this.fixture = fixture;
        TorrentFile torrent = fixture.torrent;
        this.disk = new DiskManager(dir, torrent.files(), torrent.pieceLength(), torrent.pieces().size(),
                torrent.totalLength());
        this.pieces = new PieceManager(torrent.pieces().size(), torrent.pieceLength(), torrent.totalLength());
    }

    /** Write a piece's bytes to disk and mark it complete, as the downloader does after verifying it. */
    public void complete(int piece) throws IOException {
        int length = pieces.getPieceLength(piece);
        int from = piece * fixture.pieceLength;
        disk.writeBlock(piece, 0, Arrays.copyOfRange(fixture.content, from, from + length));
        pieces.setPieceState(piece, PieceState.COMPLETE);
    }

    public void completeAll() throws IOException {
        for (int i = 0; i < pieces.getPieceCount(); i++) {
            complete(i);
        }
    }

    /** The priority the streaming layer last asked for. */
    public BitSet lastPriority() {
        return (BitSet) priority.get().clone();
    }

    /** Counts down once something waits for a piece that is not complete yet. */
    public boolean awaitWaiter(long timeout, java.util.concurrent.TimeUnit unit) throws InterruptedException {
        return waiterRegistered.await(timeout, unit);
    }

    public PieceManager pieceManager() {
        return pieces;
    }

    @Override
    public TorrentFile torrentFile() {
        return fixture.torrent;
    }

    @Override
    public CompletableFuture<Void> whenPieceComplete(int pieceIndex) {
        CompletableFuture<Void> future = pieces.whenComplete(pieceIndex);
        if (!future.isDone()) {
            waiterRegistered.countDown();
        }
        return future;
    }

    @Override
    public byte[] readBlock(int pieceIndex, int offset, int length) throws IOException {
        if (pieces.getPieceState(pieceIndex) != PieceState.COMPLETE) {
            throw new IOException("piece " + pieceIndex + " is not complete");
        }
        return disk.readBlock(pieceIndex, offset, length);
    }

    @Override
    public void prioritize(BitSet wanted) {
        priority.set((BitSet) wanted.clone());
    }

    @Override
    public void close() throws IOException {
        disk.close();
    }
}
