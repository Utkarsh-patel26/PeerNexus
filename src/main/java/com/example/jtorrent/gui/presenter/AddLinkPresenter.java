package com.example.jtorrent.gui.presenter;

/** Decides what the "Add link" box does with what was typed or pasted. */
public final class AddLinkPresenter {

  /** The outcomes. */
  public enum Status { EMPTY, ACCEPTED, REJECTED }

  /** What to do and, for a rejection, what to tell the user. */
  public record Result(Status status, String link, String message) {
  }

  /**
   * Check the text.
   *
   * @param text what the user entered
   * @return the outcome; the link is the cleaned-up text when accepted
   */
  public Result check(String text) {
    String link = text == null ? "" : text.strip();
    if (link.isEmpty()) {
      return new Result(Status.EMPTY, null, null);
    }
    if (com.example.jtorrent.share.ShareLink.isShareLink(link)) {
      try {
        com.example.jtorrent.share.ShareLink.parse(link);
        return new Result(Status.ACCEPTED, link, null);
      } catch (com.example.jtorrent.share.ShareLinkException e) {
        return new Result(Status.REJECTED, null, e.getMessage());
      }
    }
    if (link.toLowerCase(java.util.Locale.ROOT).startsWith("magnet:")) {
      return new Result(Status.ACCEPTED, link, null);
    }
    return new Result(Status.REJECTED, null,
        "This is not a link PeerNexus can open. A share link starts with peernexus:// (or is an https:// link from a "
            + "relay); a magnet link starts with magnet:");
  }
}
