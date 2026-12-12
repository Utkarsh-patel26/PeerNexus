package com.example.jtorrent.share;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.PeriodicRunner;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.persistence.DownloadState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Makes shares: hashes a file or folder where it is (nothing is copied) and serves it, and notices when it changes.
 * The hashing runs on the given executor in constant memory, reports progress and can be cancelled.
 */
public final class ShareService {

  private static final Logger logger = Logger.getLogger(ShareService.class);
  private static final long CHECK_PERIOD_MILLIS = 60_000;

  private record Watched(Share share, ShareFingerprint fingerprint) {
  }

  private final TorrentSessionManager sessions;
  private final Config config;
  private final Clock clock;
  private final Executor executor;
  private final List<Watched> watched = new CopyOnWriteArrayList<>();

  /**
   * Create the service.
   *
   * @param sessions where the shares are served from
   * @param config settings (the state directory)
   * @param periodic runs the change check
   * @param clock measures the hashing time for the estimate
   * @param executor runs the hashing
   */
  public ShareService(TorrentSessionManager sessions, Config config, PeriodicRunner periodic, Clock clock,
      Executor executor) {
    this.sessions = sessions;
    this.config = config;
    this.clock = clock;
    this.executor = executor;
    periodic.schedule(CHECK_PERIOD_MILLIS, this::checkNow);
  }

  /**
   * Share a file or folder without copying it.
   *
   * @param fileOrFolder what to share
   * @param options the choices
   * @param listener told about the hashing progress, from the hashing thread; may be null
   * @return the job
   */
  public ShareJob createShare(Path fileOrFolder, ShareOptions options, Consumer<Progress> listener) {
    ShareJob job = new ShareJob();
    executor.execute(() -> {
      try {
        Share share = make(fileOrFolder, options, listener, job);
        job.result().complete(share);
      } catch (TorrentCreator.CancelledException e) {
        job.result().cancel(false);
      } catch (IOException | RuntimeException e) {
        job.result().completeExceptionally(e);
      } catch (Exception e) {
        job.result().completeExceptionally(e);
      }
    });
    return job;
  }

  private Share make(Path input, ShareOptions options, Consumer<Progress> listener, ShareJob job) throws Exception {
    if (!Files.exists(input, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("This does not exist: " + input);
    }
    if (Files.isSymbolicLink(input)) {
      throw new IOException(input + " is a symbolic link; share the file or folder it points to");
    }
    Path root = input.toAbsolutePath().normalize();
    Path parent = root.getParent();
    if (parent == null) {
      throw new IOException("Cannot share a whole drive or the file system root: " + root);
    }
    Path stateDir = Path.of(config.getStateDirectory());
    Path sharesDir = stateDir.resolve("shares");
    Path temp = sharesDir.resolve(".hashing-" + UUID.randomUUID() + ".tmp");
    Path torrentPath = null;
    Path statePath = null;
    boolean finished = false;
    try {
      ShareFingerprint before = ShareFingerprint.capture(root);
      Files.createDirectories(sharesDir);
      TorrentCreator creator = new TorrentCreator.Builder().setPieceSize(options.pieceSize())
          .setCancellation(job::isCancelled).build();
      Instant started = clock.instant();
      creator.createTorrent(root, temp, (done, total, status) -> {
        Progress progress = Progress.at(done, total, Duration.between(started, clock.instant()));
        job.progress(progress);
        if (listener != null) {
          listener.accept(progress);
        }
      });
      if (job.isCancelled()) {
        throw new TorrentCreator.CancelledException();
      }
      TorrentFile torrent = TorrentFile.parse(temp.toFile());
      if (torrent.totalLength() == 0) {
        throw new IOException(root + " has no data to share (it is empty)");
      }
      List<String> changed = before.differences(ShareFingerprint.capture(root));
      if (!changed.isEmpty()) {
        throw new IOException("The content changed while it was being hashed: " + changed.get(0));
      }
      String hash = torrent.infoHashHex();
      if (sessions.getSession(hash) != null) {
        throw new IOException("This content is already in the list (" + hash + ")");
      }
      torrentPath = sharesDir.resolve(hash + ".torrent");
      Files.move(temp, torrentPath, StandardCopyOption.REPLACE_EXISTING);

      // Every piece was just hashed from these very bytes, so the state says so: no second pass over the data
      DownloadState state = new DownloadState(torrent.infoHash(), torrent.name(), torrent.totalLength(),
          torrent.pieces().size());
      for (int i = 0; i < torrent.pieces().size(); i++) {
        state.markPieceComplete(i);
      }
      state.setLayout("rooted");
      state.setStatus(DownloadState.DownloadStatus.SEEDING);
      statePath = stateDir.resolve(state.getStateFileName());
      state.save(statePath);

      sessions.addTorrent(torrentPath.toString(), parent.toString(), session -> session.setFallbackTrackersEnabled(false));
      sessions.startTorrent(hash);
      Share share = new Share(hash, root, torrentPath, torrent.totalLength(), creator.warnings(),
          ShareStatus.SHARING);
      watched.add(new Watched(share, ShareFingerprint.capture(root)));
      finished = true;
      return share;
    } finally {
      if (!finished) {
        Files.deleteIfExists(temp);
        if (torrentPath != null) {
          Files.deleteIfExists(torrentPath);
        }
        if (statePath != null) {
          Files.deleteIfExists(statePath);
        }
        try (var left = Files.list(sharesDir)) {
          if (left.findAny().isEmpty()) {
            Files.deleteIfExists(sharesDir);
          }
        } catch (IOException e) {
          logger.warn("Could not tidy %s: %s", sharesDir, e.getMessage());
        }
      }
    }
  }

  /** Compare every share with the disk now; a changed one stops being served. */
  public void checkNow() {
    for (Watched entry : watched) {
      Share share = entry.share();
      if (share.status() != ShareStatus.SHARING) {
        continue;
      }
      List<String> changed;
      try {
        changed = entry.fingerprint().differences(ShareFingerprint.capture(share.root()));
      } catch (IOException e) {
        changed = List.of(share.root() + " cannot be read: " + e.getMessage());
      }
      if (!changed.isEmpty()) {
        share.status(ShareStatus.CONTENT_CHANGED);
        try {
          sessions.stopTorrent(share.infoHash());
        } catch (Exception e) {
          logger.error("Could not stop the changed share %s: %s", share.infoHash(), e.getMessage());
        }
        logger.warn("Share %s stopped, content changed: %s", share.infoHash(), changed.get(0));
      }
    }
  }

  /** The ways to hand a share to somebody. */
  public record Links(String peerNexus, String https, String magnet) {
  }

  /**
   * Every form of the link to a share.
   *
   * @param share the share
   * @param identity this node (its NodeId is what the recipient checks the sender against)
   * @param relays the relays this node is registered at; the first one serves the https form
   * @param addresses direct address candidates
   * @return the links; {@code https} is null when there is no relay, {@code magnet} carries only the direct addresses
   */
  public Links linksFor(Share share, com.example.jtorrent.identity.NodeIdentity identity,
      List<java.net.URI> relays, List<String> addresses) {
    ShareLink link = ShareLink.forShare(share, identity, relays, addresses);
    String https = relays.isEmpty() ? null : link.toHttpsUri(relays.get(0));
    return new Links(link.toPeerNexusUri(), https, link.toMagnetUri());
  }

  /**
   * A QR code of a link as PNG bytes.
   *
   * @param link the link text
   * @return the PNG
   */
  public byte[] qrPng(String link) {
    return ShareQr.png(link, 480);
  }

  /**
   * Save a copy of the share's .torrent for other BitTorrent clients.
   *
   * @param share the share
   * @param target where to write it; an existing file is not overwritten
   * @throws IOException if the file exists or cannot be written
   */
  public void exportTorrent(Share share, Path target) throws IOException {
    if (Files.exists(target)) {
      throw new IOException("A file with that name already exists: " + target);
    }
    Files.copy(share.torrentFile(), target);
  }

  /**
   * The shares made by this service.
   *
   * @return every share, newest last
   */
  public List<Share> shares() {
    return watched.stream().map(Watched::share).toList();
  }
}
