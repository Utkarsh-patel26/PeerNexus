package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.identity.IdentityCorruptedException;
import com.example.jtorrent.identity.IdentityStore;
import java.io.IOException;

/** What the About dialog shows about the node identity, and the confirmation needed before a damaged one is replaced. */
public final class IdentityPresenter {

  /** The states of the identity section. */
  public enum Status { READY, NEEDS_CONFIRMATION, ERROR }

  /** What to display. */
  public record View(Status status, String nodeId, String message) {
  }

  private final IdentityStore store;

  public IdentityPresenter(IdentityStore store) {
    this.store = store;
  }

  /**
   * Load the identity (creating it on first run). A damaged file is never replaced here.
   *
   * @return what to show
   */
  public View show() {
    try {
      return new View(Status.READY, store.loadOrCreate().nodeIdText(), null);
    } catch (IdentityCorruptedException e) {
      return new View(Status.NEEDS_CONFIRMATION, null, e.getMessage());
    } catch (IOException e) {
      return new View(Status.ERROR, null, "The node identity could not be read or written: " + e.getMessage());
    }
  }

  /**
   * The user agreed to replace the damaged identity.
   *
   * @return what to show
   */
  public View confirmReset() {
    try {
      return new View(Status.READY, store.reset().nodeIdText(), null);
    } catch (IOException e) {
      return new View(Status.ERROR, null, "A new node identity could not be written: " + e.getMessage());
    }
  }
}
