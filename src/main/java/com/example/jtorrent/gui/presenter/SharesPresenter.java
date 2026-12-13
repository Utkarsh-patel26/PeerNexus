package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.share.ShareInfo;
import com.example.jtorrent.share.ShareStatus;
import com.example.jtorrent.util.FormatUtils;
import java.util.ArrayList;
import java.util.List;

/** What "My shares" shows for a share, and which actions apply to it. Kept apart from JavaFX so it can be tested. */
public final class SharesPresenter {

  private SharesPresenter() {
  }

  /**
   * The one-line summary of a share.
   *
   * @param info the share
   * @return text such as {@code report.pdf - Sharing - 1.2 MB - 2 connected, 1 finished}
   */
  public static String line(ShareInfo info) {
    StringBuilder text = new StringBuilder(info.name()).append(" - ").append(statusText(info.status())).append(" - ")
        .append(FormatUtils.formatSize(info.totalBytes()));
    if (info.status() == ShareStatus.SHARING) {
      text.append(" - ").append(info.peers().size()).append(" connected, ").append(info.finishedCount())
          .append(" finished");
      if (info.uploadRate() > 0) {
        text.append(" - ").append(FormatUtils.formatSize((long) info.uploadRate())).append("/s");
      }
    }
    if (info.terms().expiresAt() != null) {
      text.append(" - until ").append(info.terms().expiresAt());
    }
    if (info.terms().maxCopies() > 0) {
      text.append(" - stops after ").append(info.terms().maxCopies()).append(" copies");
    }
    return text.toString();
  }

  /**
   * The detail lines under a share: who is connected and how, and whether the sender may leave.
   *
   * @param info the share
   * @return lines to show
   */
  public static List<String> details(ShareInfo info) {
    List<String> lines = new ArrayList<>();
    lines.add(info.path());
    for (ShareInfo.Peer peer : info.peers()) {
      lines.add(peer.address() + " via " + peer.via() + " - " + peer.percent() + "%");
    }
    if (info.status() == ShareStatus.SHARING) {
      lines.add(info.safeToGoOffline() ? "Safe to go offline: someone already holds a whole copy"
          : info.peers().isEmpty() ? "Keep this running until someone has finished"
          : "Stay online: nobody holds a whole copy yet");
    }
    if (info.status() == ShareStatus.CONTENT_CHANGED) {
      lines.add("A file changed after it was shared. Share it again to serve the new content.");
    }
    return lines;
  }

  /**
   * Whether pausing applies.
   *
   * @param info the share
   * @return true when it is being served
   */
  public static boolean canPause(ShareInfo info) {
    return info.status() == ShareStatus.SHARING;
  }

  /**
   * Whether resuming applies.
   *
   * @param info the share
   * @return true when it was paused or ran out (a changed one cannot be resumed)
   */
  public static boolean canResume(ShareInfo info) {
    return info.status() == ShareStatus.PAUSED || info.status() == ShareStatus.EXPIRED;
  }

  private static String statusText(ShareStatus status) {
    return switch (status) {
      case HASHING -> "Preparing";
      case SHARING -> "Sharing";
      case PAUSED -> "Paused";
      case EXPIRED -> "Expired";
      case CONTENT_CHANGED -> "Content changed";
    };
  }
}
