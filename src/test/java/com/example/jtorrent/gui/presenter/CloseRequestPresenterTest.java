package com.example.jtorrent.gui.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.gui.presenter.CloseRequestPresenter.Action;
import org.junit.jupiter.api.Test;

/** What closing the main window does, decided without JavaFX. */
class CloseRequestPresenterTest {

    private final Config config = new Config();
    private final CloseRequestPresenter presenter = new CloseRequestPresenter(config);

    @Test
    void withATrayTheWindowIsHiddenAndTheDownloadsKeepRunning() {
        assertThat(presenter.onCloseRequested(true)).isEqualTo(Action.HIDE_TO_TRAY);
    }

    @Test
    void theOptionToQuitInsteadIsHonouredEvenWithATray() {
        config.setCloseToTray(false);

        assertThat(presenter.onCloseRequested(true)).isEqualTo(Action.QUIT);
    }

    @Test
    void withoutATrayTheWindowCannotBeBroughtBackSoClosingQuits() {
        assertThat(presenter.onCloseRequested(false)).isEqualTo(Action.QUIT);
    }

    @Test
    void theOptionIsReadAtEveryCloseSoChangingItInTheSettingsTakesEffectAtOnce() {
        assertThat(presenter.onCloseRequested(true)).isEqualTo(Action.HIDE_TO_TRAY);
        config.setCloseToTray(false);
        assertThat(presenter.onCloseRequested(true)).isEqualTo(Action.QUIT);
        config.setCloseToTray(true);
        assertThat(presenter.onCloseRequested(true)).isEqualTo(Action.HIDE_TO_TRAY);
    }
}
