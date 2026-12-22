package com.example.jtorrent.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.BitSet;
import org.junit.jupiter.api.Test;

/** Choosing a piece: what the peer has, what is still needed, the file priorities, and the pieces to leave out. */
class PieceManagerSelectionTest {

    private static final int PIECE = 65536;

    @Test
    void peerEligibilityTracksSkipsResetsAndRestoredPriorities() {
        PieceManager pieces = manager(4);
        int[] levels = {0, 3, 0, 1};
        pieces.setPieceLevels(levels);
        levels[0] = 2;
        assertThat(pieces.needsAnyOf(of(0, 2))).isFalse();
        assertThat(pieces.needsAnyOf(of(3))).isTrue();
        assertThat(pieces.selectPiece(of(1, 3), PieceSelectionStrategy.SEQUENTIAL, of(1))).isEqualTo(-1);
        pieces.setPieceState(1, PieceState.COMPLETE);
        pieces.setPieceState(3, PieceState.COMPLETE);
        assertThat(pieces.isComplete()).isTrue();
        assertThat(pieces.needsAnyOf(of(0, 1, 2, 3))).isFalse();
        pieces.resetPiece(2);
        assertThat(pieces.isComplete()).isTrue();
        pieces.resetPiece(1);
        assertThat(pieces.isComplete()).isFalse();
        assertThat(pieces.needsAnyOf(of(1))).isTrue();
        pieces.setPieceLevels(new int[4]);
        assertThat(pieces.isComplete()).isTrue();
        pieces.setPieceLevels(null);
        assertThat(pieces.needsAnyOf(of(2))).isTrue();
        assertThat(pieces.needsAnyOf(of(3))).isFalse();
        assertThat(pieces.getCompleteBitfield()).isEqualTo(of(3));
    }

    @Test
    void concurrentSelectorsKeepIndependentMasks() {
        PieceManager pieces = manager(4096);
        java.util.stream.IntStream.range(0, 32).parallel().forEach(i -> {
            int index = i * 127;
            BitSet peer = of(index, index + 1);
            BitSet excluded = of(index);
            for (int round = 0; round < 500; round++) {
                int selected = pieces.selectPiece(peer, PieceSelectionStrategy.SEQUENTIAL, excluded);
                if (selected != index + 1) {
                    throw new AssertionError("Unexpected selection " + selected);
                }
            }
            assertThat(peer).isEqualTo(of(index, index + 1));
            assertThat(excluded).isEqualTo(of(index));
        });
    }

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
    void hintedBlockWalkWrapsAndStillHonorsPendingWritesAndShortTail() {
        int block = PieceManager.BLOCK_SIZE;
        PieceManager pieces = new PieceManager(1, 4 * block, 3 * block + 7L);
        pieces.markBlockReceived(0, block);
        BlockInfo tail = pieces.nextMissingBlock(0, 2, (p, offset) -> offset == 2 * block);
        assertThat(tail.offset()).isEqualTo(3 * block);
        assertThat(tail.length()).isEqualTo(7);
        pieces.markBlockReceived(0, tail.offset());
        assertThat(pieces.nextMissingBlock(0, 2, (p, offset) -> offset == 2 * block).offset()).isZero();
        assertThat(pieces.nextMissingBlock(0, 4, (p, offset) -> true)).isNull();
    }

    @Test
    void completeSeedReplacementPreservesPartialCountsAndSnapshots() {
        PieceManager pieces = manager(4);
        BitSet all = of(0, 1, 2, 3);
        pieces.updatePeerBitfield("a", all);
        pieces.updatePeerBitfield("b", all);
        all.clear();
        pieces.peerHasPiece("a", 0);
        pieces.updatePeerBitfield("b", of(0, 1, 3));
        assertThat(pieces.selectPiece(of(0, 1, 2, 3), PieceSelectionStrategy.RAREST_FIRST)).isEqualTo(2);
        pieces.updatePeerBitfield("a", of(1, 2, 3));
        pieces.updatePeerBitfield("b", of(0, 1, 2, 3));
        assertThat(pieces.selectPiece(of(0, 1, 2, 3), PieceSelectionStrategy.RAREST_FIRST)).isZero();
        pieces.peerHasPiece("a", 0);
        pieces.removePeer("b");
        pieces.removePeer("b");
        pieces.updatePeerBitfield("c", of(0, 1));
        assertThat(pieces.selectPiece(of(0, 1, 2, 3), PieceSelectionStrategy.RAREST_FIRST)).isEqualTo(2);
    }

    @Test
    void incrementalHaveAndDisconnectUpdateRarityExactlyOnce() {
        PieceManager pieces = manager(3);
        pieces.updatePeerBitfield("seed", of(0, 1, 2));
        pieces.updatePeerBitfield("other", of(1));
        pieces.peerHasPiece("other", 0);
        pieces.peerHasPiece("other", 0);
        pieces.peerHasPiece("other", 3);
        assertThat(pieces.selectPiece(of(0, 1, 2), PieceSelectionStrategy.RAREST_FIRST)).isEqualTo(2);
        pieces.removePeer("other");
        pieces.peerHasPiece("other", 0);
        assertThat(pieces.selectPiece(of(0, 1, 2), PieceSelectionStrategy.RAREST_FIRST)).isZero();
    }

    @Test
    void partialMapsSurviveTransitionsAndOnlyTheLastNewBlockTriggersVerification() {
        PieceManager pieces = new PieceManager(2, 32768, 32769);
        assertThat(pieces.getMissingBlocks(0)).hasSize(2);
        assertThat(pieces.markBlockReceived(0, 16384)).isFalse();
        assertThat(pieces.markBlockReceived(0, 0)).isTrue();
        assertThat(pieces.markBlockReceived(0, 0)).isFalse();
        pieces.setPieceState(0, PieceState.COMPLETE);
        assertThat(pieces.getMissingBlocks(0)).isEmpty();
        assertThat(pieces.nextMissingBlock(0, (p, o) -> false)).isNull();
        assertThat(pieces.hasBlock(0, 16384)).isTrue();
        assertThat(pieces.markBlockReceived(1, 0)).isTrue();
        pieces.setPieceState(1, PieceState.COMPLETE);
        assertThat(pieces.getCompleteBitfield()).isEqualTo(of(0, 1));
        pieces.resetPiece(0);
        assertThat(pieces.hasBlock(0, 0)).isFalse();
        assertThat(pieces.getCompleteBitfield()).isEqualTo(of(1));
        assertThat(pieces.getMissingBlocks(0)).hasSize(2);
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

    @Test
    void aPeerIsWorthAskingOnlyWhileItHasAPieceWeStillNeed() {
        PieceManager pieces = manager(10);

        assertThat(pieces.needsAnyOf(of(2, 3))).isTrue();
        assertThat(pieces.needsAnyOf(new BitSet())).isFalse();
        assertThat(pieces.needsAnyOf(null)).isFalse();
        pieces.setPieceState(2, PieceState.COMPLETE);
        assertThat(pieces.needsAnyOf(of(2))).isFalse();
        assertThat(pieces.needsAnyOf(of(2, 3))).isTrue();
    }

    @Test
    void theNextIncompletePieceSkipsCompleteOnes() {
        PieceManager pieces = manager(5);
        pieces.setPieceState(0, PieceState.COMPLETE);
        pieces.setPieceState(1, PieceState.COMPLETE);

        assertThat(pieces.nextIncompletePiece(0)).isEqualTo(2);
        assertThat(pieces.nextIncompletePiece(3)).isEqualTo(3);
        pieces.setPieceState(3, PieceState.COMPLETE);
        pieces.setPieceState(4, PieceState.COMPLETE);
        assertThat(pieces.nextIncompletePiece(3)).isEqualTo(-1);
    }

    @Test
    void theNextMissingBlockPassesOverBlocksTheFilterSkipsAndTheShortLastBlock() {
        PieceManager pieces = new PieceManager(2, 40_000, 80_000); // 3 blocks per piece: 16384, 16384, 7232
        pieces.markBlockReceived(0, 0);

        assertThat(pieces.nextMissingBlock(0, (piece, offset) -> false).offset()).isEqualTo(16384);
        assertThat(pieces.nextMissingBlock(0, (piece, offset) -> offset == 16384).offset()).isEqualTo(32768);
        assertThat(pieces.nextMissingBlock(0, (piece, offset) -> offset == 16384).length()).isEqualTo(7232);
        assertThat(pieces.nextMissingBlock(0, (piece, offset) -> true)).isNull();
    }

    @Test
    void rarestFirstLooksAtTheNextFewThousandPiecesNotAllOfThem() {
        PieceManager pieces = manager(10_000);
        BitSet everyone = new BitSet();
        everyone.set(0, 10_000);
        BitSet most = new BitSet();
        most.set(0, 10_000);
        most.clear(5000);
        pieces.updatePeerBitfield("a", most);
        pieces.updatePeerBitfield("b", most);
        BitSet rare = new BitSet(); // only "c" has piece 5000, far beyond the window: piece 0 is chosen
        rare.set(5000);
        pieces.updatePeerBitfield("c", rare);

        assertThat(pieces.selectPiece(everyone, PieceSelectionStrategy.RAREST_FIRST, null)).isEqualTo(0);
    }

    @Test
    void rarestFirstPrefersTheRarerPieceWithinTheWindow() {
        PieceManager pieces = manager(10_000);
        BitSet everyone = new BitSet();
        everyone.set(0, 10_000);
        BitSet most = new BitSet();
        most.set(0, 10_000);
        most.clear(700);
        pieces.updatePeerBitfield("a", most);
        pieces.updatePeerBitfield("b", most);
        BitSet one = new BitSet();
        one.set(700);
        pieces.updatePeerBitfield("c", one);

        assertThat(pieces.selectPiece(everyone, PieceSelectionStrategy.RAREST_FIRST, null)).isEqualTo(700);
    }
}
