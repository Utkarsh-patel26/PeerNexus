package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.core.TrackerStatus;

/** How a tracker's status is written in the Trackers table (no JavaFX). */
public final class TrackerRowPresenter {

  /**
   * A row of the tracker table.
   *
   * @param url announce URL
   * @param status Not contacted, Working or Error
   * @param seeders seeders reported on the last good announce, "-" if none yet
   * @param leechers leechers reported on the last good announce, "-" if none yet
   * @param peers peers returned on the last good announce, "-" if none yet
   * @param lastAnnounce time since the last announce
   * @param message the tracker's message or the error
   */
  public record Row(String url, String status, String seeders, String leechers, String peers, String lastAnnounce,
      String message) {
  }

  private TrackerRowPresenter() {
  }

  /**
   * Build the row for a tracker.
   *
   * @param status what is known about it
   * @param nowMs the current time on the clock the status was recorded with
   * @return row
   */
  public static Row row(TrackerStatus status, long nowMs) {
    boolean answered = status.state() == TrackerStatus.State.OK
        || status.state() == TrackerStatus.State.FAILED && status.announces() > 0
            && (status.seeders() > 0 || status.leechers() > 0 || status.peers() > 0);
    String text = switch (status.state()) {
      case NOT_CONTACTED -> "Not contacted";
      case OK -> "Working";
      case FAILED -> "Error";
    };
    return new Row(status.url(), text, answered ? String.valueOf(status.seeders()) : "-",
        answered ? String.valueOf(status.leechers()) : "-", answered ? String.valueOf(status.peers()) : "-",
        age(status, nowMs), status.message() == null ? "" : status.message());
  }

  private static String age(TrackerStatus status, long nowMs) {
    if (status.lastAnnounceMs() < 0) {
      return "never";
    }
    long seconds = Math.max(0, (nowMs - status.lastAnnounceMs()) / 1000);
    if (seconds < 60) {
      return seconds + "s ago";
    }
    if (seconds < 3600) {
      return seconds / 60 + "m " + seconds % 60 + "s ago";
    }
    return seconds / 3600 + "h " + seconds % 3600 / 60 + "m ago";
  }
}
