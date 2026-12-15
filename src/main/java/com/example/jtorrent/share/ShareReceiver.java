package com.example.jtorrent.share;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.core.TorrentSessionManager;
import java.nio.file.Path;

/** Turns a pasted or clicked share link into a running download. */
public final class ShareReceiver {

  /**
   * What became of a private share after it was downloaded.
   *
   * @param path where the decrypted content is, or null
   * @param error what went wrong, or null
   */
  public record Outcome(Path path, String error) {
  }

  private static final java.util.Map<String, Outcome> OUTCOMES = new java.util.concurrent.ConcurrentHashMap<>();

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
    configure(session, link, null);
  }

  /**
   * Point a session at the sender named by a link, with the paths to reach it other than the link's addresses.
   *
   * @param session the session of the share
   * @param link the share link
   * @param paths the relay and punched paths to the sender, or null to use the link's addresses only
   */
  public static void configure(TorrentSession session, ShareLink link, SenderPaths paths) {
    session.setFallbackTrackersEnabled(false);
    // with a relay the sender may still be coming online, so wait longer; without one, say so after half a minute
    session.setMetadataRetries(paths == null ? 15 : 60, 2000);
    session.setInitialPeers(link.socketAddresses());
    session.setLinkSender(link.nodeId());
    session.setSenderPaths(paths);
    session.setPrivateShare(link.contentKey() != null);
    session.setShareKey(link.contentKey());
  }

  /**
   * The relays a link names, as endpoints (a relay address that cannot be read is skipped).
   *
   * @param link the share link
   * @return the endpoints, in the link's order
   */
  public static java.util.List<com.example.jtorrent.relay.RelayEndpoint> relaysOf(ShareLink link) {
    java.util.List<com.example.jtorrent.relay.RelayEndpoint> relays = new java.util.ArrayList<>();
    for (java.net.URI uri : link.relays()) {
      try {
        relays.add(com.example.jtorrent.relay.RelayEndpoint.parse(uri.toString()));
      } catch (IllegalArgumentException e) {
        // a relay this build cannot use; the others are still tried
      }
    }
    return relays;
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
      configure(session, link, sessions.senderPathsFor(link));
      session.holdForFileSelection(chooseFiles);
    });
    sessions.remember(hash, new com.example.jtorrent.persistence.DownloadList.Entry("link", linkText.strip(),
        saveDirectory.toAbsolutePath().toString()));
    OUTCOMES.remove(hash); // what became of an earlier receive of this share no longer counts
    watchCompletion(hash, link, saveDirectory);
    return hash;
  }

  /**
   * What became of a private share that was received.
   *
   * @param hash the info hash in hex
   * @return the outcome, or empty while it is still downloading
   */
  public static java.util.Optional<Outcome> outcome(String hash) {
    return java.util.Optional.ofNullable(OUTCOMES.get(hash));
  }

  /**
   * Decrypt a downloaded private share into {@code saveDirectory}. The encrypted copy stays until
   * {@link #discard(Path)} (a session may still hold its files open).
   *
   * @param downloaded the folder the torrent was saved in
   * @param key the key from the link
   * @param saveDirectory where the content goes
   * @return what became of it
   */
  public static Outcome decrypt(Path downloaded, byte[] key, Path saveDirectory) {
    try {
      return new Outcome(PrivateShareFiles.decrypt(downloaded, key, saveDirectory), null);
    } catch (java.io.IOException | RuntimeException e) {
      // the message never carries the key; the encrypted copy stays so nothing is lost
      return new Outcome(null, e.getMessage());
    }
  }

  /** How many times a share whose data went bad on disk is downloaded again before the person is told. */
  public static final int MAX_REPAIRS = 3;

  /**
   * After a chunk would not decrypt: find out whether pieces on this computer's disk went bad, and if so make the
   * download fetch them again (the saved state is forgotten, so the next start checks every piece against the torrent's
   * hashes and downloads the ones that do not match).
   *
   * @param torrent the share's torrent
   * @param folder the folder the share was saved in
   * @param failure what the decryption reported
   * @param stateFile the download's saved state
   * @param stopSession stops the download, so that it does not write its state again; run only when pieces are bad
   * @return true when bad pieces were found and the state was reset; false when the pieces on disk are fine, which
   *     means the data was bad when the sender made it and downloading again cannot help
   * @throws java.io.IOException if the files cannot be read
   */
  public static boolean scheduleRepair(com.example.jtorrent.parser.TorrentFile torrent, Path folder,
      PrivateCipher.AuthenticationException failure, Path stateFile, Runnable stopSession)
      throws java.io.IOException {
    if (failure.chunk() < 0 || failure.file() < 0) {
      return false;
    }
    java.util.List<Integer> pieces = ShareRepair.piecesOfChunk(torrent, PrivateShareFiles.storedName(failure.file()),
        failure.file(), failure.chunk());
    if (ShareRepair.damagedPieces(torrent, folder, pieces).isEmpty()) {
      return false;
    }
    stopSession.run();
    java.nio.file.Files.deleteIfExists(stateFile);
    return true;
  }

  /**
   * Remove the encrypted copy of a private share once it has been decrypted.
   *
   * @param downloaded the folder the torrent was saved in
   */
  public static void discard(Path downloaded) {
    PrivateShareFiles.delete(downloaded);
  }

  /** The event names only the info hash: act on it only when this receiver's own download is the one that finished. */
  private boolean isCompleteHere(String hash) {
    TorrentSession session = sessions.getSession(hash);
    return session != null && session.getTorrentFile() != null && session.isComplete();
  }

  private void watchCompletion(String hash, ShareLink link, Path saveDirectory) {
    byte[] key = link.contentKey();
    java.util.concurrent.atomic.AtomicBoolean once = new java.util.concurrent.atomic.AtomicBoolean();
    java.util.concurrent.atomic.AtomicInteger repairs = new java.util.concurrent.atomic.AtomicInteger();
    com.example.jtorrent.events.EventBus.getInstance().subscribe(
        com.example.jtorrent.events.TorrentStateChangedEvent.class, event -> {
          if (!hash.equals(java.util.HexFormat.of().formatHex(event.getInfoHash()))
              || event.getNewStatus() != com.example.jtorrent.persistence.DownloadState.DownloadStatus.COMPLETED
              || !isCompleteHere(hash)
              || !once.compareAndSet(false, true)) {
            return;
          }
          Thread.ofVirtual().name("private-share-decrypt").start(() -> {
            TorrentSession session = sessions.getSession(hash);
            String name = session == null ? "" : session.getName();
            if (key == null) {
              if (PrivateShareFiles.looksPrivate(name)) {
                OUTCOMES.put(hash, new Outcome(null, "This is a private share and the link is missing its key (k=): "
                    + "ask the sender for the whole link"));
              }
              return;
            }
            Path downloaded = saveDirectory.resolve(name);
            Outcome outcome;
            try {
              outcome = new Outcome(PrivateShareFiles.decrypt(downloaded, key, saveDirectory), null);
            } catch (PrivateCipher.AuthenticationException e) {
              if (session != null && session.getTorrentFile() != null && repairs.get() < MAX_REPAIRS
                  && repair(hash, link, session, downloaded, e)) {
                repairs.incrementAndGet();
                once.set(false); // the next time the download completes, decrypt again
                return;
              }
              outcome = new Outcome(null, e.getMessage());
            } catch (java.io.IOException | RuntimeException e) {
              outcome = new Outcome(null, e.getMessage());
            }
            if (outcome.error() == null) {
              try {
                sessions.removeTorrent(hash); // closes the files, so the encrypted copy can go
                discard(downloaded);
              } catch (Exception e) {
                // it stays in the list; the content is already in place
              }
            }
            OUTCOMES.put(hash, outcome);
          });
        });
  }

  private boolean repair(String hash, ShareLink link, TorrentSession session, Path downloaded,
      PrivateCipher.AuthenticationException failure) {
    try {
      Path stateFile = Path.of(sessions.getConfig().getStateDirectory(), hash + ".state");
      if (!scheduleRepair(session.getTorrentFile(), downloaded, failure, stateFile, () -> {
        try {
          sessions.stopTorrent(hash); // frees its place in the queue too, so that starting it again does something
        } catch (Exception e) {
          session.stop();
        }
      })) {
        return false;
      }
      TorrentSession again = sessions.getSession(hash);
      if (again != null) {
        configure(again, link, sessions.senderPathsFor(link)); // the sender is dialled the way it was the first time
      }
      sessions.startTorrent(hash);
      return true;
    } catch (Exception e) {
      return false;
    }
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
