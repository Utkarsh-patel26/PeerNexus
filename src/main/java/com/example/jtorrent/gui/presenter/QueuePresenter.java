package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;

/** What the download list shows for a torrent, and the queue actions behind its buttons and menu (no JavaFX). */
public final class QueuePresenter {

  private final TorrentSessionManager sessions;

  /**
   * Create the presenter.
   *
   * @param sessions the manager that owns the torrents and the queue
   */
  public QueuePresenter(TorrentSessionManager sessions) {
    this.sessions = sessions;
  }

  /**
   * The status text of a torrent.
   *
   * @param session the torrent
   * @return Queued, Completed, Downloading, Seeding or Paused
   */
  public String status(TorrentSession session) {
    String hash = sessions.hashOf(session);
    if (hash != null && sessions.isQueued(hash)) {
      return "Queued";
    }
    if (session.isRunning()) {
      return session.isComplete() ? "Seeding" : "Downloading";
    }
    return session.isComplete() ? "Completed" : "Paused";
  }

  /**
   * Stop a torrent and keep it out of the queue.
   *
   * @param session the torrent
   * @throws Exception if the manager does not know it
   */
  public void pause(TorrentSession session) throws Exception {
    sessions.stopTorrent(requireHash(session));
  }

  /**
   * Ask for a torrent to run: it starts at once or waits in the queue.
   *
   * @param session the torrent
   * @throws Exception if the manager does not know it
   */
  public void resume(TorrentSession session) throws Exception {
    sessions.startTorrent(requireHash(session));
  }

  /**
   * Change a torrent's queue priority.
   *
   * @param session the torrent
   * @param move top, up, down or bottom
   */
  public void move(TorrentSession session, String move) {
    sessions.moveInQueue(requireHash(session), move);
  }

  private String requireHash(TorrentSession session) {
    String hash = sessions.hashOf(session);
    if (hash == null) {
      throw new IllegalArgumentException("Torrent is not in the list");
    }
    return hash;
  }
}
