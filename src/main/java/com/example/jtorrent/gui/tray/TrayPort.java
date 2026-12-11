package com.example.jtorrent.gui.tray;

import java.util.function.Consumer;

/** The operating system's tray, behind an interface so everything above it can be tested with a fake. */
public interface TrayPort {

  /** A menu entry of the tray icon. */
  enum Command {
    SHOW("Show PeerNexus"),
    PAUSE_ALL("Pause All"),
    RESUME_ALL("Resume All"),
    ADD_TORRENT("Add Torrent..."),
    OPEN_FOLDER("Open Downloads Folder"),
    EXIT("Exit");

    private final String label;

    Command(String label) {
      this.label = label;
    }

    public String label() {
      return label;
    }
  }

  /** What the icon looks like. */
  enum Icon { IDLE, DOWNLOADING, SEEDING }

  /**
   * Put the icon in the tray.
   *
   * @param onCommand called when a menu entry is chosen
   * @param onActivate called when the icon itself is double-clicked
   * @return false if the tray could not be used
   */
  boolean install(Consumer<Command> onCommand, Runnable onActivate);

  /**
   * Change the tooltip and icon.
   *
   * @param tooltip text shown when hovering
   * @param icon icon to show
   */
  void update(String tooltip, Icon icon);

  /**
   * Show a balloon message.
   *
   * @param title title
   * @param message text
   */
  void notify(String title, String message);

  /** Take the icon out of the tray. */
  void remove();
}
