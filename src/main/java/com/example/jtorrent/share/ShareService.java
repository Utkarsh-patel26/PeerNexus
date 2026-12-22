package com.example.jtorrent.share;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.PeriodicRunner;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.persistence.DownloadState;
import com.example.jtorrent.util.FormatUtils;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Makes shares: hashes a file or folder where it is (nothing is copied) and serves it, and notices when it changes.
 * The hashing runs on the given executor in constant memory, reports progress and can be cancelled.
 */
public final class ShareService implements AutoCloseable {

  private static final Logger logger = Logger.getLogger(ShareService.class);
  private static final long CHECK_PERIOD_MILLIS = 60_000;

  private record Watched(Share share, ShareFingerprint fingerprint) {
  }

  private final TorrentSessionManager sessions;
  private final Config config;
  private final Clock clock;
  private final Executor executor;
  private final CopyOnWriteArrayList<Watched> watched = new CopyOnWriteArrayList<>();
  private final ShareStore store;
  private List<ShareStore.Entry> savedShares = new java.util.ArrayList<>();
  private final Runnable cancelCheck;
  private final AtomicBoolean closed = new AtomicBoolean();
  private final java.util.Set<ShareJob> queued = java.util.concurrent.ConcurrentHashMap.newKeySet();
  private final java.util.Set<String> publishing = java.util.concurrent.ConcurrentHashMap.newKeySet();
  private volatile java.util.function.BiConsumer<Share, String> finishedListener = (share, peer) -> { };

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
    this.store = new ShareStore(Path.of(config.getStateDirectory()));
    restore();
    cancelCheck = periodic.schedule(CHECK_PERIOD_MILLIS, this::checkNow);
  }

  /** Stop the periodic checks. The application owns the hashing executor and active torrent sessions. */
  @Override
  public void close() {
    if (closed.compareAndSet(false, true)) {
      for (ShareJob job : queued) {
        if (queued.remove(job)) {
          job.cancel();
          job.result().cancel(false);
        }
      }
      cancelCheck.run();
    }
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
    queued.add(job);
    if (closed.get()) {
      queued.remove(job);
      throw new IllegalStateException("The share service is closed");
    }
    Runnable task = () -> {
      if (!queued.remove(job)) {
        return;
      }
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
    };
    try {
      executor.execute(task);
    } catch (RuntimeException rejected) {
      queued.remove(job);
      throw rejected;
    }
    return job;
  }

  private Share make(Path input, ShareOptions options, Consumer<Progress> listener, ShareJob job) throws Exception {
    java.util.function.BooleanSupplier cancelled = () -> closed.get() || job.isCancelled()
        || Thread.currentThread().isInterrupted();
    if (cancelled.getAsBoolean()) {
      throw new TorrentCreator.CancelledException();
    }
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
    Path cache = null;
    byte[] key = null;
    boolean finished = false;
    String reserved = null;
    try {
      ShareFingerprint before = ShareFingerprint.capture(root);
      Files.createDirectories(sharesDir);
      Path payload = root;
      long plainBytes = -1;
      if (options.privateShare()) {
        key = PrivateShareFiles.newKey();
        Path cacheParent = stateDir.resolve("private");
        Files.createDirectories(cacheParent);
        long needed = PrivateShareFiles.estimate(root);
        long free = Files.getFileStore(cacheParent).getUsableSpace();
        if (needed + (64L << 20) > free) {
          throw new IOException("A private share keeps an encrypted copy of the content: it needs about "
              + FormatUtils.formatSize(needed) + " in " + cacheParent + ", where only " + FormatUtils.formatSize(free)
              + " is free");
        }
        PrivateShareFiles.Encrypted encrypted = PrivateShareFiles.encrypt(root, cacheParent, key, cancelled);
        cache = encrypted.folder();
        payload = cache;
        plainBytes = encrypted.plainBytes();
      }
      TorrentCreator creator = new TorrentCreator.Builder().setPieceSize(options.pieceSize())
          .setPrivate(options.privateShare()).setCancellation(cancelled).build();
      Instant started = clock.instant();
      creator.createTorrent(payload, temp, (done, total, status) -> {
        Progress progress = Progress.at(done, total, Duration.between(started, clock.instant()));
        job.progress(progress);
        if (listener != null) {
          listener.accept(progress);
        }
      });
      if (cancelled.getAsBoolean()) {
        throw new TorrentCreator.CancelledException();
      }
      TorrentFile torrent = TorrentFile.parse(temp.toFile());
      if (torrent.totalLength() == 0) {
        throw new IOException(root + " has no data to share (it is empty)");
      }
      ShareFingerprint afterHashing = ShareFingerprint.capture(root);
      List<String> changed = before.differences(afterHashing);
      if (!changed.isEmpty()) {
        throw new IOException("The content changed while it was being hashed: " + changed.get(0));
      }
      String hash = torrent.infoHashHex();
      if (!publishing.add(hash)) {
        throw new IOException("This content is already being shared (" + hash + ")");
      }
      reserved = hash;
      if (sessions.getSession(hash) != null || watched.stream().anyMatch(w -> w.share().infoHash().equals(hash))) {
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

      boolean encrypted = key != null;
      String saveParent = encrypted ? cache.getParent().toString() : parent.toString();
      sessions.addTorrent(torrentPath.toString(), saveParent, session -> {
        session.setFallbackTrackersEnabled(false);
        session.setPrivateShare(encrypted);
      });
      sessions.startTorrent(hash);
      List<String> warnings = new java.util.ArrayList<>(creator.warnings());
      if (encrypted) {
        warnings.add("A private share keeps an encrypted copy of " + FormatUtils.formatSize(torrent.totalLength())
            + " in " + cache.getParent());
      }
      Share share = new Share(hash, root, torrentPath, encrypted ? plainBytes : torrent.totalLength(), warnings,
          ShareStatus.SHARING);
      share.privateData(key, cache);
      watched.add(new Watched(share, afterHashing));
      persist();
      finished = true;
      return share;
    } finally {
      try {
        if (!finished) {
          discardIncompleteShare(temp, torrentPath, statePath, cache, sharesDir);
        }
      } finally {
        if (reserved != null) {
          publishing.remove(reserved);
        }
      }
    }
  }

  private static void discardIncompleteShare(Path temp, Path torrentPath, Path statePath, Path cache,
      Path sharesDir) throws IOException {
    Files.deleteIfExists(temp);
    if (torrentPath != null) {
      Files.deleteIfExists(torrentPath);
    }
    if (statePath != null) {
      Files.deleteIfExists(statePath);
    }
    if (cache != null) {
      PrivateShareFiles.delete(cache);
    }
    try (var left = Files.list(sharesDir)) {
      if (left.findAny().isEmpty()) {
        Files.deleteIfExists(sharesDir);
      }
    } catch (IOException e) {
      logger.warn("Could not tidy %s: %s", sharesDir, e.getMessage());
    }
  }

  /** Compare every share with the disk now; a changed one stops being served; an expired one stops too. */
  public void checkNow() {
    for (Watched entry : watched) {
      if (closed.get()) {
        return;
      }
      Share share = entry.share();
      if (share.status() != ShareStatus.SHARING) {
        continue;
      }
      noteFinishers(share);
      if (expired(share)) {
        stopServing(share, ShareStatus.EXPIRED);
        logger.info("Share %s expired", share.infoHash());
        continue;
      }
      List<String> changed;
      try {
        changed = entry.fingerprint().differences(ShareFingerprint.capture(share.root()));
      } catch (IOException e) {
        changed = List.of(share.root() + " cannot be read: " + e.getMessage());
      }
      if (closed.get()) {
        return;
      }
      if (!changed.isEmpty()) {
        stopServing(share, ShareStatus.CONTENT_CHANGED);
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
   * @return the links; {@code https} is null when there is no relay, {@code magnet} carries only the direct addresses and
   *     is null for a private share, which other clients cannot read
   */
  public Links linksFor(Share share, com.example.jtorrent.identity.NodeIdentity identity,
      List<java.net.URI> relays, List<String> addresses) {
    ShareLink link = ShareLink.forShare(share, identity, relays, addresses);
    String https = relays.isEmpty() ? null : link.toHttpsUri(relays.get(0));
    return new Links(link.toPeerNexusUri(), https, link.contentKey() == null ? link.toMagnetUri() : null);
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
   * Save a copy of a public share's .torrent for other BitTorrent clients.
   *
   * @param infoHash the share
   * @param target where to write it; an existing file is not overwritten
   * @throws IOException if the share is private (its pieces are encrypted, other clients could not read them), the file
   *     exists or cannot be written
   */
  public void exportTorrent(String infoHash, Path target) throws IOException {
    Share share = find(infoHash).share();
    if (share.isPrivate()) {
      throw new IOException("A private share is encrypted: another BitTorrent client could not read its .torrent");
    }
    exportTorrent(share, target);
  }

  private boolean expired(Share share) {
    ShareTerms terms = share.terms();
    if (terms.expiresAt() != null && !clock.instant().isBefore(terms.expiresAt())) {
      return true;
    }
    return terms.maxCopies() > 0 && share.finishedCount() >= terms.maxCopies();
  }

  private void stopServing(Share share, ShareStatus status) {
    share.status(status);
    try {
      sessions.stopTorrent(share.infoHash());
    } catch (Exception e) {
      logger.warn("Could not stop share %s: %s", share.infoHash(), e.getMessage());
    }
    persist();
  }

  /** Count the peers that now hold the whole share and tell the listener about each new one. */
  private void noteFinishers(Share share) {
    com.example.jtorrent.core.TorrentSession session = sessions.getSession(share.infoHash());
    if (session == null || session.getTorrentFile() == null) {
      return;
    }
    int pieces = session.getTorrentFile().pieceCount();
    boolean added = false;
    for (com.example.jtorrent.core.ActivePeer peer : session.getActivePeersSnapshot()) {
      if (ShareStats.copies(List.of(java.util.Optional.ofNullable(peer.getBitfield()).orElse(new java.util.BitSet())),
          pieces) == 1) {
        String who = peer.getAddress().getAddress().getHostAddress();
        if (share.finishedBy().add(who)) {
          added = true;
          finishedListener.accept(share, who);
        }
      }
    }
    if (added) {
      persist();
    }
  }

  private Watched find(String infoHash) {
    for (Watched entry : watched) {
      if (entry.share().infoHash().equals(infoHash)) {
        return entry;
      }
    }
    throw new IllegalArgumentException("No such share: " + infoHash);
  }

  /**
   * Set when a share stops by itself.
   *
   * @param infoHash the share
   * @param terms the date and the number of copies
   */
  public void setTerms(String infoHash, ShareTerms terms) {
    Share share = find(infoHash).share();
    share.terms(terms);
    if (share.status() == ShareStatus.SHARING && expired(share)) {
      stopServing(share, ShareStatus.EXPIRED);
      return;
    }
    if (share.status() == ShareStatus.EXPIRED) {
      // A replacement allowance starts a new period, but only resume may start serving.
      share.resetFinished();
      share.status(ShareStatus.PAUSED);
    }
    persist();
  }

  /**
   * Stop serving a share without forgetting it.
   *
   * @param infoHash the share
   */
  public void pause(String infoHash) {
    Share share = find(infoHash).share();
    if (share.status() == ShareStatus.SHARING) {
      stopServing(share, ShareStatus.PAUSED);
    }
  }

  /**
   * Serve a paused or expired share again (an expired one has its limits cleared), unless its content changed.
   *
   * @param infoHash the share
   * @throws IOException if the content changed since it was shared or the share cannot be started
   */
  public void resume(String infoHash) throws IOException {
    Watched entry = find(infoHash);
    Share share = entry.share();
    if (share.status() == ShareStatus.CONTENT_CHANGED) {
      throw new IOException("The content changed after it was shared: share it again");
    }
    List<String> changed = entry.fingerprint().differences(ShareFingerprint.capture(share.root()));
    if (!changed.isEmpty()) {
      share.status(ShareStatus.CONTENT_CHANGED);
      persist();
      throw new IOException("The content changed after it was shared: " + changed.get(0));
    }
    if (share.status() == ShareStatus.PAUSED && expired(share)) {
      share.status(ShareStatus.EXPIRED);
      persist();
      throw new IOException("The share expired while paused. Set new limits or resume again without limits.");
    }
    try {
      if (sessions.getSession(infoHash) == null) {
        registerShare(share);
      }
      sessions.startTorrent(infoHash);
    } catch (Exception e) {
      throw new IOException("Could not start the share: " + e.getMessage(), e);
    }
    if (share.status() == ShareStatus.EXPIRED) {
      share.terms(ShareTerms.NONE);
      share.resetFinished();
    }
    share.status(ShareStatus.SHARING);
    persist();
  }

  /**
   * Stop sharing and forget the share. The user's files are not touched.
   *
   * @param infoHash the share
   * @throws IOException if the share cannot be removed
   */
  public void unshare(String infoHash) throws IOException {
    Watched entry = find(infoHash);
    com.example.jtorrent.core.TorrentSession running = sessions.getSession(infoHash);
    try {
      sessions.removeTorrent(infoHash);
    } catch (IllegalArgumentException e) {
      // already gone from the list
    } catch (Exception e) {
      throw new IOException("Could not stop the share: " + e.getMessage(), e);
    }
    forget(entry);
    awaitStopped(running);
    Files.deleteIfExists(entry.share().torrentFile());
    Files.deleteIfExists(Path.of(config.getStateDirectory()).resolve(infoHash + ".state"));
    if (entry.share().cache() != null && !PrivateShareFiles.delete(entry.share().cache())) {
      throw new IOException("The share was removed but its encrypted copy could not be deleted: "
          + entry.share().cache());
    }
  }

  /** A session stopped during its start still creates files until it notices: wait for it before deleting any. */
  private static void awaitStopped(com.example.jtorrent.core.TorrentSession session) throws IOException {
    if (session == null) {
      return;
    }
    try {
      if (!session.awaitStartFinished(30, java.util.concurrent.TimeUnit.SECONDS)) {
        throw new IOException("The share's session did not stop in time");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted while the share stopped", e);
    }
  }

  /**
   * How a share stands now.
   *
   * @param infoHash the share
   * @return its status, peers and numbers
   */
  public ShareInfo info(String infoHash) {
    Share share = find(infoHash).share();
    com.example.jtorrent.core.TorrentSession session = sessions.getSession(infoHash);
    List<ShareInfo.Peer> peers = new java.util.ArrayList<>();
    List<java.util.BitSet> bitfields = new java.util.ArrayList<>();
    double rate = 0;
    long uploaded = 0;
    int pieces = 0;
    if (session != null && session.getTorrentFile() != null) {
      pieces = session.getTorrentFile().pieceCount();
      rate = session.getUploadRateBytesPerSec();
      uploaded = session.getTotalUploadedBytes();
      for (com.example.jtorrent.core.ActivePeer peer : session.getActivePeersSnapshot()) {
        if (!peer.isConnected()) {
          continue;
        }
        java.util.BitSet held = peer.getBitfield();
        bitfields.add(held);
        double peerRate = peer.getStats() == null ? 0 : peer.getStats().getUploadRateBytesPerSec();
        int percent = ShareStats.percent(held, pieces);
        peers.add(new ShareInfo.Peer(ShareInfo.endpoint(peer.getAddress()),
            peer.getConnection().pathKind().label(), peerRate, percent));
      }
    }
    int copies = ShareStats.copies(bitfields, pieces);
    int availability = copies == peers.size() ? copies : ShareStats.availability(bitfields, pieces);
    return new ShareInfo(infoHash, share.root().getFileName().toString(), share.root().toString(), share.status(),
        share.totalBytes(), peers, rate, uploaded, copies, share.finishedCount(),
        availability, copies > 0, share.terms(), share.isPrivate());
  }

  private synchronized void forget(Watched entry) throws IOException {
    watched.remove(entry);
    try {
      commitShares();
    } catch (IOException failure) {
      if (entry.share().status() == ShareStatus.SHARING) {
        entry.share().status(ShareStatus.PAUSED);
      }
      watched.addIfAbsent(entry);
      throw failure;
    }
  }

  private synchronized void persist() {
    try {
      commitShares();
    } catch (IOException e) {
      logger.warn("Could not save the list of shares: %s", e.getMessage());
    }
  }

  private void commitShares() throws IOException {
    List<ShareStore.Entry> entries = new java.util.ArrayList<>();
    for (Watched entry : watched) {
      Share share = entry.share();
      byte[] key = share.contentKey();
      entries.add(new ShareStore.Entry(share.infoHash(), share.root().toString(), share.torrentFile().toString(),
          share.totalBytes(), share.status(), share.terms(), share.finishedCount(),
          key == null ? null : java.util.HexFormat.of().formatHex(key),
          share.cache() == null ? null : share.cache().toString()));
    }
    store.commit(savedShares, entries);
    savedShares = entries;
  }

  private void registerShare(Share share) throws Exception {
    boolean encrypted = share.isPrivate();
    Path payload = encrypted ? share.cache() : share.root().toAbsolutePath();
    sessions.addTorrent(share.torrentFile().toString(), payload.getParent().toString(), session -> {
      session.setFallbackTrackersEnabled(false);
      session.setPrivateShare(encrypted);
    });
  }

  /** Bring back the shares of an earlier run: they are served again unless paused, expired or changed. */
  private void restore() {
    var restored = new java.util.HashSet<String>();
    for (ShareStore.Entry entry : store.load()) {
      if (restored.contains(entry.infoHash())) {
        store.preserveBeforeSave();
        continue;
      }
      Path root;
      Path torrent;
      Path cache = null;
      byte[] key = null;
      try {
        root = Path.of(entry.root());
        torrent = Path.of(entry.torrent());
        if (entry.key() != null || entry.cache() != null) {
          if (entry.key() == null || entry.key().length() != 2 * PrivateCipher.KEY_LENGTH
              || entry.cache() == null || entry.cache().isBlank()) {
            store.preserveBeforeSave();
            logger.warn("Skipping an incomplete private share");
            continue;
          }
          key = java.util.HexFormat.of().parseHex(entry.key());
          cache = Path.of(entry.cache());
        }
      } catch (IllegalArgumentException invalidEntry) {
        // Path and hex parsing errors can contain private data.
        store.preserveBeforeSave();
        logger.warn("Skipping a share with an invalid path or private key");
        continue;
      }
      if (!Files.exists(root) || !Files.isRegularFile(torrent)) {
        continue;
      }
      ShareStatus status = entry.status() == ShareStatus.HASHING ? ShareStatus.SHARING : entry.status();
      Share share = new Share(entry.infoHash(), root, torrent, entry.bytes(), List.of(), status);
      share.terms(entry.terms());
      share.restoreFinished(entry.finished());
      if (status == ShareStatus.SHARING && expired(share)) {
        share.status(ShareStatus.EXPIRED);
      }
      if (key != null) {
        share.privateData(key, cache);
      }
      ShareFingerprint fingerprint;
      try {
        fingerprint = ShareFingerprint.capture(root);
      } catch (IOException e) {
        continue;
      }
      restored.add(entry.infoHash());
      savedShares.add(entry);
      watched.add(new Watched(share, fingerprint));
      if (share.status() == ShareStatus.SHARING && sessions.getSession(entry.infoHash()) == null) {
        try {
          registerShare(share);
          sessions.startTorrent(entry.infoHash());
        } catch (Exception e) {
          logger.warn("Could not bring back share %s: %s", entry.infoHash(), e.getMessage());
        }
      }
    }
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
