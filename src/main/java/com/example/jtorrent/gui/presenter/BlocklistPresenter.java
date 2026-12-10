package com.example.jtorrent.gui.presenter;

import java.io.File;

/**
 * The settings dialog's "Import blocklist" action: loads a P2P plaintext or eMule .dat list and says what happened,
 * without depending on JavaFX.
 */
public final class BlocklistPresenter {

  /** Where an imported list goes. */
  public interface Target {
    /**
     * Load the list.
     *
     * @param file blocklist file
     * @return number of entries loaded
     */
    int importBlocklist(File file);
  }

  /** Result of an import, with a message for the dialog. */
  public record Outcome(boolean ok, int entries, String message) {
  }

  private final Target target;

  /**
   * Create a presenter.
   *
   * @param target receives the file
   */
  public BlocklistPresenter(Target target) {
    this.target = target;
  }

  /**
   * Import a list.
   *
   * @param file the chosen file, or null if the user cancelled
   * @return outcome
   */
  public Outcome importFrom(File file) {
    if (file == null) {
      return new Outcome(false, 0, "No file chosen");
    }
    if (!file.isFile() || !file.canRead()) {
      return new Outcome(false, 0, "Cannot read " + file.getName());
    }
    int entries = target.importBlocklist(file);
    if (entries == 0) {
      return new Outcome(false, 0, "No blocklist entries found in " + file.getName()
          + " (supported: P2P plaintext, eMule .dat, CIDR, ranges, single addresses)");
    }
    return new Outcome(true, entries, "Imported " + entries + (entries == 1 ? " entry" : " entries") + " from "
        + file.getName());
  }
}
