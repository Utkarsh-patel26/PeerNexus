package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.gui.presenter.FileProgressPresenter.FileProgress;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Per-file progress from the completed pieces: files do not line up with pieces, so pieces are split between files. */
class FileProgressPresenterTest {

    private static BitSet pieces(int... done) {
        BitSet bits = new BitSet();
        for (int piece : done) {
            bits.set(piece);
        }
        return bits;
    }

    @Test
    void aSingleFileHasTheFractionOfItsPiecesThatAreComplete() {
        // 4 pieces of 100 bytes, the last one is short (50): 350 bytes
        List<FileProgress> result = FileProgressPresenter.compute(List.of("a.bin"), List.of(350L), 100, pieces(0, 3));

        assertThat(result).hasSize(1);
        assertThat(result.get(0).doneBytes()).isEqualTo(150);
        assertThat(result.get(0).progress()).isEqualTo(150 / 350.0);
        assertThat(result.get(0).path()).isEqualTo("a.bin");
    }

    @Test
    void aPieceSharedByTwoFilesCountsForBothByTheBytesInEach() {
        // files 120 + 80 bytes, pieces of 100: piece 1 covers bytes 100..199 = 20 bytes of a and 80 bytes of b
        List<FileProgress> result = FileProgressPresenter.compute(List.of("a", "b"), List.of(120L, 80L), 100,
                pieces(1));

        assertThat(result.get(0).doneBytes()).isEqualTo(20);
        assertThat(result.get(1).doneBytes()).isEqualTo(80);
        assertThat(result.get(1).progress()).isEqualTo(1.0);
    }

    @Test
    void nothingDoneIsZeroAndEverythingDoneIsOne() {
        List<String> paths = List.of("a", "b", "c");
        List<Long> sizes = List.of(30L, 250L, 21L);

        assertThat(FileProgressPresenter.compute(paths, sizes, 64, new BitSet())).allSatisfy(
                f -> assertThat(f.progress()).isZero());
        assertThat(FileProgressPresenter.compute(paths, sizes, 64, pieces(0, 1, 2, 3, 4))).allSatisfy(
                f -> assertThat(f.progress()).isEqualTo(1.0));
    }

    @Test
    void emptyFilesAreCompleteAndTheInputsMayBeEmpty() {
        List<FileProgress> result = FileProgressPresenter.compute(List.of("empty", "x"), List.of(0L, 10L), 16,
                new BitSet());

        assertThat(result.get(0).progress()).isEqualTo(1.0);
        assertThat(result.get(1).progress()).isZero();
        assertThat(FileProgressPresenter.compute(List.of(), List.of(), 16, new BitSet())).isEmpty();
    }
}
