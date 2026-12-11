package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.BitSet;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Piece levels (0 skip, 1 low, 2 normal, 3 high) steer every selection strategy and decide when a download is complete. */
class PieceManagerLevelsTest {

    private static final int PIECES = 12;
    private static final int PIECE = 16384;

    private static BitSet all() {
        BitSet all = new BitSet(PIECES);
        all.set(0, PIECES);
        return all;
    }

    private static PieceManager manager(int... levels) {
        PieceManager manager = new PieceManager(PIECES, PIECE, (long) PIECES * PIECE);
        manager.setPieceLevels(levels);
        return manager;
    }

    private static int[] levels(int skipFrom, int skipTo) {
        int[] levels = new int[PIECES];
        java.util.Arrays.fill(levels, 2);
        for (int i = skipFrom; i <= skipTo; i++) {
            levels[i] = 0;
        }
        return levels;
    }

    @Test
    void aSkippedPieceIsNeverSelectedByAnyStrategy() {
        for (PieceSelectionStrategy strategy : PieceSelectionStrategy.values()) {
            PieceManager manager = manager(levels(3, 7));
            Set<Integer> selected = new HashSet<>();
            for (int i = 0; i < 200; i++) {
                int piece = manager.selectPiece(all(), strategy);
                if (piece >= 0) {
                    selected.add(piece);
                }
            }

            assertThat(selected).as(strategy.name()).isNotEmpty().doesNotContain(3, 4, 5, 6, 7);
        }
    }

    @Test
    void aSkippedPieceIsNeverAPriorityCandidate() {
        PieceManager manager = manager(levels(3, 7));
        manager.setPriorityPieces(all());

        assertThat(manager.getPriorityCandidates(all())).containsExactly(0, 1, 2, 8, 9, 10, 11);
    }

    @Test
    void theDownloadIsCompleteWhenEveryWantedPieceIsComplete() {
        PieceManager manager = manager(levels(3, 7));
        for (int i = 0; i < PIECES; i++) {
            if (i < 3 || i > 7) {
                assertThat(manager.isComplete()).as("before piece " + i).isFalse();
                manager.setPieceState(i, PieceState.COMPLETE);
            }
        }

        assertThat(manager.isComplete()).isTrue();
        assertThat(manager.selectPiece(all(), PieceSelectionStrategy.RAREST_FIRST)).as("nothing left to ask for")
                .isEqualTo(-1);
    }

    @Test
    void withoutLevelsEveryPieceIsWanted() {
        PieceManager manager = new PieceManager(PIECES, PIECE, (long) PIECES * PIECE);
        for (int i = 0; i < PIECES - 1; i++) {
            manager.setPieceState(i, PieceState.COMPLETE);
        }

        assertThat(manager.isComplete()).isFalse();
        manager.setPieceState(PIECES - 1, PieceState.COMPLETE);
        assertThat(manager.isComplete()).isTrue();
    }

    @Test
    void highPiecesComeBeforeNormalOnesAndLowPiecesOnlyWhenNothingElseIsLeft() {
        int[] levels = new int[PIECES];
        java.util.Arrays.fill(levels, 2);
        levels[9] = 3;
        levels[10] = 3;
        levels[0] = 1;
        levels[1] = 1;
        PieceManager manager = manager(levels);

        java.util.List<Integer> order = new java.util.ArrayList<>();
        for (int i = 0; i < PIECES; i++) {
            int piece = manager.selectPiece(all(), PieceSelectionStrategy.SEQUENTIAL);
            order.add(piece);
            manager.setPieceState(piece, PieceState.COMPLETE);
        }

        assertThat(order.subList(0, 2)).containsExactlyInAnyOrder(9, 10);
        assertThat(order.subList(order.size() - 2, order.size())).containsExactlyInAnyOrder(0, 1);
        assertThat(order).doesNotHaveDuplicates().doesNotContain(-1);
    }

    @Test
    void levelsCanBeChangedWhileTheDownloadRuns() {
        PieceManager manager = manager(levels(3, 7));
        assertThat(manager.selectPiece(bits(5), PieceSelectionStrategy.RAREST_FIRST)).isEqualTo(-1);

        manager.setPieceLevels(levels(0, -1));

        assertThat(manager.selectPiece(bits(5), PieceSelectionStrategy.RAREST_FIRST)).isEqualTo(5);
    }

    private static BitSet bits(int... indexes) {
        BitSet set = new BitSet();
        for (int i : indexes) {
            set.set(i);
        }
        return set;
    }
}
