package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.config.Config;

/**
 * Decides what closing the main window does: hide it in the tray (the downloads keep running) or quit. Hiding is only
 * possible when the tray icon is installed, because otherwise nothing could bring the window back.
 */
public final class CloseRequestPresenter {

  /** What closing the main window does. */
  public enum Action {
    HIDE_TO_TRAY, QUIT
  }

  private final Config config;

  /**
   * Create the presenter.
   *
   * @param config the shared configuration, read at every close so a change in the settings applies at once
   */
  public CloseRequestPresenter(Config config) {
    this.config = config;
  }

  /**
   * The user closed the main window.
   *
   * @param trayInstalled whether the tray icon is showing
   * @return what to do
   */
  public Action onCloseRequested(boolean trayInstalled) {
    return trayInstalled && config.isCloseToTray() ? Action.HIDE_TO_TRAY : Action.QUIT;
  }
}
