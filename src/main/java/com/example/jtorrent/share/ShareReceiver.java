package com.example.jtorrent.share;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import java.nio.file.Path;

/** Turns a pasted or clicked share link into a running download. */
public final class ShareReceiver {

  private final TorrentSessionManager sessions;

  public ShareReceiver(TorrentSessionManager sessions) {
    this.sessions = sessions;
  }

  /**
   * The magnet a session is started from: the hash and the name only; where to find the sender is set by
   * {@link #configure}.
   *
   * @param link the share link
   * @return a magnet URI
   */
  public static String magnetOf(ShareLink link) {
    return "magnet:?xt=urn:btih:" + link.infoHashHex() + (link.name() == null ? ""
        : "&dn=" + java.net.URLEncoder.encode(link.name(), java.nio.charset.StandardCharsets.UTF_8));
  }

  /**
   * Point a session at the sender named by a link and keep it off the public trackers.
   *
   * @param session the session of the share
   * @param link the share link
   */
  public static void configure(TorrentSession session, ShareLink link) {
    session.setFallbackTrackersEnabled(false);
    session.setMetadataRetries(60, 2000);
    session.setInitialPeers(link.socketAddresses());
    session.setLinkSender(link.nodeId());
  }

  /**
   * Add a share to the list without starting it.
   *
   * @param linkText a peernexus://, https:// or magnet: link
   * @param saveDirectory where to save it
   * @return the info hash (hex)
   * @throws ShareLinkException if the link is malformed
   * @throws Exception if the torrent cannot be added (for example it is already in the list)
   */
  public String add(String linkText, Path saveDirectory) throws Exception {
    return add(linkText, saveDirectory, false);
  }

  /**
   * Add a share to the list without starting it.
   *
   * @param linkText a peernexus://, https:// or magnet: link
   * @param saveDirectory where to save it
   * @param chooseFiles true to wait, once the file list is known, until the choice of files is confirmed
   * @return the info hash (hex)
   * @throws ShareLinkException if the link is malformed
   * @throws Exception if the torrent cannot be added (for example it is already in the list)
   */
  public String add(String linkText, Path saveDirectory, boolean chooseFiles) throws Exception {
    ShareLink link = ShareLink.parse(linkText);
    String hash = sessions.addTorrent(magnetOf(link), saveDirectory.toString(), session -> {
      configure(session, link);
      session.holdForFileSelection(chooseFiles);
    });
    sessions.remember(hash, new com.example.jtorrent.persistence.DownloadList.Entry("link", linkText.strip(),
        saveDirectory.toAbsolutePath().toString()));
    return hash;
  }

  /**
   * Start receiving a share.
   *
   * @param linkText a peernexus://, https:// or magnet: link
   * @param saveDirectory where to save it (a folder share gets its own folder inside)
   * @return the info hash (hex)
   * @throws ShareLinkException if the link is malformed
   * @throws Exception if the download cannot be started
   */
  public String receive(String linkText, Path saveDirectory) throws Exception {
    String hash = add(linkText, saveDirectory);
    sessions.startTorrent(hash);
    return hash;
  }
}
