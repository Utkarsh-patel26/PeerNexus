package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.BitSet;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** Piece completion notification and the priority list that streaming uses. */
class PieceManagerStreamingTest {

    private static final int PIECE = 16384;

    private PieceManager manager() {
        return new PieceManager(20, PIECE, 20L * PIECE);
    }

    private static BitSet bits(int... indexes) {
        BitSet set = new BitSet();
        for (int i : indexes) {
            set.set(i);
        }
        return set;
    }

    @Test
    void streamSelectionSkipsExcludedFinishedUnavailableAndReservedPieces() {
        var pieces = manager();
        var levels = new int[20];
        java.util.Arrays.fill(levels, 1);
        levels[2] = 0;
        pieces.setPieceLevels(levels);
        pieces.setPriorityPieces(bits(1, 2, 3, 4, 5, 6, 99));
        pieces.setPieceState(3, PieceState.COMPLETE);
        BitSet peer = bits(2, 3, 4, 5, 6, 7);
        var visited = new java.util.ArrayList<Integer>();
        BlockInfo result = pieces.nextPriorityBlock(peer, (piece, offset) -> {
            visited.add(piece);
            return piece == 4;
        });
        assertThat(result.pieceIndex()).isEqualTo(5);
        assertThat(visited).containsExactly(4, 5);
        assertThat(pieces.nextPriorityBlock(peer, (i, offset) -> true)).isNull();
        pieces.setPriorityPieces(null);
        assertThat(pieces.nextPriorityBlock(peer, (i, offset) -> false)).isNull();
    }

    @Test
    void aPiecesFutureCompletesWhenItBecomesComplete() {
        PieceManager manager = manager();
        CompletableFuture<Void> future = manager.whenComplete(4);
        assertThat(future).isNotDone();

        manager.setPieceState(4, PieceState.COMPLETE);

        assertThat(future).isCompleted();
    }

    @Test
    void aPieceThatIsAlreadyCompleteGivesACompletedFuture() {
        PieceManager manager = manager();
        manager.setPieceState(2, PieceState.COMPLETE);

        assertThat(manager.whenComplete(2)).isCompleted();
    }

    @Test
    void otherPiecesDoNotCompleteIt() {
        PieceManager manager = manager();
        CompletableFuture<Void> future = manager.whenComplete(4);

        manager.setPieceState(5, PieceState.COMPLETE);
        manager.setPieceState(4, PieceState.DOWNLOADING);

        assertThat(future).isNotDone();
    }

    @Test
    void aPieceThatIsResetAfterCompletingWaitsAgain() {
        PieceManager manager = manager();
        manager.setPieceState(3, PieceState.COMPLETE);
        manager.setPieceState(3, PieceState.MISSING);

        assertThat(manager.whenComplete(3)).isNotDone();
    }

    @Test
    void priorityCandidatesAreThePriorityPiecesThePeerHasThatAreNotCompleteInOrder() {
        PieceManager manager = manager();
        manager.setPriorityPieces(bits(5, 6, 7, 9));
        manager.setPieceState(6, PieceState.COMPLETE);

        assertThat(manager.getPriorityCandidates(bits(5, 6, 7, 10))).containsExactly(5, 7);
        assertThat(manager.getPriorityCandidates(bits(10, 11))).isEmpty();
        assertThat(manager.getPriorityCandidates(null)).isEmpty();
    }

    @Test
    void clearingThePriorityMeansNoCandidates() {
        PieceManager manager = manager();
        manager.setPriorityPieces(bits(5));

        manager.setPriorityPieces(new BitSet());

        assertThat(manager.getPriorityCandidates(bits(5))).isEmpty();
        assertThat(manager.getPriorityPieces().isEmpty()).isTrue();
    }

    @Test
    void thePriorityIsACopy() {
        PieceManager manager = manager();
        BitSet wanted = bits(5);
        manager.setPriorityPieces(wanted);

        wanted.set(8);
        manager.getPriorityPieces().set(9);

        assertThat(manager.getPriorityPieces().stream().boxed()).containsExactly(5);
    }
}
