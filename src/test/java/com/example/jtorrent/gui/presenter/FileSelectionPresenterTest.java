package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class FileSelectionPresenterTest {

    private final FileSelectionPresenter presenter = new FileSelectionPresenter(
            List.of("a.bin", "sub/b.bin", "c.bin"), List.of(40_000L, 100_000L, 60_000L));

    @Test
    void everyFileStartsTickedWithItsSize() {
        assertThat(presenter.rows()).extracting(FileSelectionPresenter.Row::path)
                .containsExactly("a.bin", "sub/b.bin", "c.bin");
        assertThat(presenter.rows()).extracting(FileSelectionPresenter.Row::size)
                .containsExactly("39.1 KB", "97.7 KB", "58.6 KB");
        assertThat(presenter.rows()).allMatch(FileSelectionPresenter.Row::selected);
        assertThat(presenter.summary()).isEqualTo("3 of 3 files, 195.3 KB");
        assertThat(presenter.skipped()).isEmpty();
    }

    @Test
    void untickingAFileChangesTheSummaryAndTheSkippedList() {
        presenter.select(1, false);

        assertThat(presenter.summary()).isEqualTo("2 of 3 files, 97.7 KB");
        assertThat(presenter.skipped()).containsExactly(1);
        assertThat(presenter.rows().get(1).selected()).isFalse();
        assertThat(presenter.canConfirm()).isTrue();
    }

    @Test
    void nothingTickedCannotBeConfirmed() {
        presenter.selectNone();

        assertThat(presenter.canConfirm()).isFalse();
        assertThat(presenter.summary()).isEqualTo("0 of 3 files, 0 B");
        assertThat(presenter.skipped()).containsExactly(0, 1, 2);

        presenter.selectAll();

        assertThat(presenter.canConfirm()).isTrue();
        assertThat(presenter.skipped()).isEmpty();
    }

    @Test
    void aFileThatDoesNotExistIsIgnoredNotAnError() {
        presenter.select(7, false);
        presenter.select(-1, false);

        assertThat(presenter.skipped()).isEmpty();
    }
}
