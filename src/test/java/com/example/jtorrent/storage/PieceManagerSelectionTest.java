package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.BitSet;
import org.junit.jupiter.api.Test;

/** Choosing a piece: what the peer has, what is still needed, the file priorities, and the pieces to leave out. */
class PieceManagerSelectionTest {

    private static final int PIECE = 65536;

    private static PieceManager manager(int pieces) {
        return new PieceManager(pieces, PIECE, (long) pieces * PIECE);
    }

    private static BitSet of(int... pieces) {
        BitSet set = new BitSet();
        for (int piece : pieces) {
            set.set(piece);
        }
        return set;
    }

    @Test
    void piecesToLeaveOutAreNotChosen() {
        PieceManager pieces = manager(10);

        assertThat(pieces.selectPiece(of(1, 2, 3), PieceSelectionStrategy.RAREST_FIRST, of(1))).isEqualTo(2);
        assertThat(pieces.selectPiece(of(1, 2, 3), PieceSelectionStrategy.SEQUENTIAL, of(1, 2))).isEqualTo(3);
        assertThat(pieces.selectPiece(of(1, 2), PieceSelectionStrategy.RAREST_FIRST, of(1, 2))).isEqualTo(-1);
    }

    @Test
    void piecesToLeaveOutAreNotChosenWhenPiecesHaveLevels() {
        PieceManager pieces = manager(10);
        int[] levels = new int[10];
        java.util.Arrays.fill(levels, 2);
        levels[5] = 3;
        levels[6] = 3;
        pieces.setPieceLevels(levels);

        assertThat(pieces.selectPiece(of(2, 5, 6), PieceSelectionStrategy.RAREST_FIRST, of(5))).isEqualTo(6);
        assertThat(pieces.selectPiece(of(2, 5, 6), PieceSelectionStrategy.RAREST_FIRST, null)).isEqualTo(5);
    }

    @Test
    void theHighestLevelThePeerCanSupplyComesFirstAndLevelZeroNeverIsChosen() {
        PieceManager pieces = manager(10);
        int[] levels = new int[10];
        java.util.Arrays.fill(levels, 2);
        levels[1] = 1;
        levels[4] = 3;
        levels[7] = 0;
        pieces.setPieceLevels(levels);

        assertThat(pieces.selectPiece(of(1, 2, 4), PieceSelectionStrategy.SEQUENTIAL, null)).isEqualTo(4);
        assertThat(pieces.selectPiece(of(1, 2), PieceSelectionStrategy.SEQUENTIAL, null)).isEqualTo(2);
        assertThat(pieces.selectPiece(of(1), PieceSelectionStrategy.SEQUENTIAL, null)).isEqualTo(1);
        assertThat(pieces.selectPiece(of(7), PieceSelectionStrategy.SEQUENTIAL, null)).isEqualTo(-1);
        pieces.setPieceState(4, PieceState.COMPLETE);
        assertThat(pieces.selectPiece(of(1, 2, 4), PieceSelectionStrategy.SEQUENTIAL, null)).isEqualTo(2);
    }

    @Test
    void theRarestPieceIsChosenAmongThoseThePeerHasAndWeNeed() {
        PieceManager pieces = manager(10);
        pieces.updatePeerBitfield("a", of(1, 2, 3));
        pieces.updatePeerBitfield("b", of(1, 2));
        pieces.updatePeerBitfield("c", of(1));
        pieces.setPieceState(3, PieceState.COMPLETE);

        assertThat(pieces.selectPiece(of(1, 2, 3), PieceSelectionStrategy.RAREST_FIRST, null)).isEqualTo(2);
    }

    @Test
    void theCountsFollowEveryChangeOfState() {
        PieceManager pieces = manager(10);

        pieces.setPieceState(1, PieceState.DOWNLOADING);
        pieces.setPieceState(2, PieceState.DOWNLOADING);
        pieces.setPieceState(3, PieceState.COMPLETE);
        assertThat(pieces.getCompletedCount()).isEqualTo(1);
        assertThat(pieces.getDownloadingCount()).isEqualTo(2);

        pieces.setPieceState(2, PieceState.COMPLETE);
        pieces.resetPiece(3);
        pieces.setPieceState(1, PieceState.DOWNLOADING); // the same state again changes nothing
        assertThat(pieces.getCompletedCount()).isEqualTo(1);
        assertThat(pieces.getDownloadingCount()).isEqualTo(1);
        assertThat(pieces.selectPiece(of(2, 3), PieceSelectionStrategy.SEQUENTIAL, null)).isEqualTo(3);
    }
}
