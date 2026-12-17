package com.example.jtorrent.core;

import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.config.Config;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.MagnetLink;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.metadata.MetadataFetcher;
import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.peer.Message;
import com.example.jtorrent.peer.PeerConnection;
import com.example.jtorrent.persistence.DownloadState;
import com.example.jtorrent.scheduler.BandwidthLimiter;
import com.example.jtorrent.scheduler.Choker;
import com.example.jtorrent.scheduler.PeerConnectionManager;
import com.example.jtorrent.scheduler.PeerStats;
import com.example.jtorrent.storage.BlockRequestTracker;
import com.example.jtorrent.storage.BlockWriter;
import com.example.jtorrent.storage.DiskManager;
import com.example.jtorrent.storage.PieceManager;
import com.example.jtorrent.storage.PieceState;
import com.example.jtorrent.storage.PieceVerifier;
import com.example.jtorrent.util.FormatUtils;
import com.example.jtorrent.tracker.AnnounceRequest;
import com.example.jtorrent.tracker.AnnounceResponse;
import com.example.jtorrent.tracker.HttpTrackerClient;
import com.example.jtorrent.tracker.PeerEndpoint;
import com.example.jtorrent.tracker.UdpTrackerClient;
import com.example.jtorrent.ui.DownloadTui;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.util.Comparator;
import java.util.stream.Collectors;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.BitSet;

/**
 * Main orchestrator for BitTorrent download sessions.
 * Coordinates all components: trackers, DHT, peers, storage, scheduling.
 */
public class TorrentSession implements PeerControl, TransferView {

  private static final int STATE_SAVE_INTERVAL_MS = 15000; // 15 seconds

  private final URI input;
  private final Path outputDir;
  private volatile Path contentDir;
  private volatile boolean fallbackTrackers = true;
  private volatile com.example.jtorrent.storage.RootFolder.Lister folderLister =
      com.example.jtorrent.storage.RootFolder.system();
  private volatile boolean holdForSelection;
  private volatile int metadataRetries;
  private volatile long metadataRetryDelayMillis = 2000;
  private volatile boolean awaitingSelection;
  private final java.util.concurrent.CompletableFuture<Void> selectionConfirmed =
      new java.util.concurrent.CompletableFuture<>();
  private volatile com.example.jtorrent.storage.DiskSpace diskSpace = com.example.jtorrent.storage.DiskSpace.SYSTEM;
  private volatile List<InetSocketAddress> initialPeers = List.of();

  /**
   * Peers the trackers and the DHT named while the metadata of a magnet link was fetched. A tracker is not asked again
   * before its interval is up, so these are the peers the download starts with.
   */
  private volatile List<InetSocketAddress> metadataPeers = List.of();
  private volatile byte[] linkSender;
  private volatile com.example.jtorrent.share.SenderPaths senderPaths;
  private final java.util.concurrent.atomic.AtomicBoolean upgrading = new java.util.concurrent.atomic.AtomicBoolean();
  private volatile java.util.function.Supplier<com.example.jtorrent.utp.UdpPort> udpPortSource;
  private volatile com.example.jtorrent.utp.UdpPort ownUdpPort;
  private final java.util.concurrent.atomic.AtomicInteger utpConnections =
      new java.util.concurrent.atomic.AtomicInteger();
  private volatile java.util.function.Supplier<com.example.jtorrent.identity.NodeIdentity> identitySource;
  private com.example.jtorrent.identity.NodeIdentity ownIdentity;
  private final java.util.concurrent.atomic.AtomicInteger noiseConnections =
      new java.util.concurrent.atomic.AtomicInteger();
  private final Config config;
  private final Logger logger;
  private final AtomicBoolean running = new AtomicBoolean(false);
  private final AtomicBoolean completed = new AtomicBoolean(false);

  private TorrentFile torrentFile;
  private PieceManager pieceManager;
  private DiskManager diskManager;
  private PieceVerifier pieceVerifier;
  private Choker choker;
  private BandwidthLimiter bandwidthLimiter;
  private PeerConnectionManager connectionManager;
  /** True when the limiter and connection manager belong to the application and are shared by all torrents. */
  private boolean sharedLimits;
  private java.util.function.BiFunction<byte[], byte[], PeerConnection> peerConnectionFactory = PeerConnection::new;
  private final java.util.concurrent.atomic.AtomicInteger verificationFailures =
      new java.util.concurrent.atomic.AtomicInteger();
  /** Peers turned away because a connection limit was reached; retried when a slot frees up. */
  private final java.util.Queue<InetSocketAddress> deferredPeers = new java.util.concurrent.ConcurrentLinkedQueue<>();
  private BlockRequestTracker requestTracker;
  private IPBanlistManager banlist;
  private TransferStats transferStats;
  private RequestScheduler requestScheduler;
  private UploadHandler uploadHandler;
  private DhtNode dhtNode;
  private final java.util.concurrent.atomic.AtomicInteger dhtGeneration = new java.util.concurrent.atomic.AtomicInteger();
  private DownloadState downloadState;
  private DownloadTui tui;
  private Thread stateSaverThread;
  private Thread schedulerThread;
  private ConcurrentHashMap<InetSocketAddress, ActivePeer> activePeers = new ConcurrentHashMap<>();

  /** Peers that dialled in (upload side); shown in the peer table but never used as block sources. */
  private final ConcurrentHashMap<InetSocketAddress, ActivePeer> inboundPeers =
      new ConcurrentHashMap<>();
  private static final int MAX_PEERS_GLOBAL = 80; // Increased from 50 for better throughput
  /** Bytes of received blocks that may wait for the disk before the network threads are made to wait. */
  private static final int WRITE_BEHIND_BYTES = 32 * 1024 * 1024;
  private static final int MAX_CONCURRENT_WORKERS = 200; // Limit concurrent download workers

  // Mapping from choker peer ID (address string) to PeerConnection for sending
  // CHOKE/UNCHOKE
  private final ConcurrentHashMap<String, PeerConnection> peerIdToConnection = new ConcurrentHashMap<>();
  // Track which peers we've sent UNCHOKE to (to avoid duplicate messages)
  private final Set<String> currentlyUnchokedPeers = ConcurrentHashMap.newKeySet();

  // Incoming peer listener for uploads
  private InboundListener ownListener;

  // Peer statistics tracking
  private final AtomicLong totalSeeders = new AtomicLong(0);
  private final AtomicLong totalLeechers = new AtomicLong(0);
  private final AtomicLong connectedSeeders = new AtomicLong(0);
  private volatile TrackerAnnouncer trackerAnnouncer;
  private final java.util.concurrent.atomic.AtomicBoolean completedAnnounced =
      new java.util.concurrent.atomic.AtomicBoolean(false);
  private static final long STOP_ANNOUNCE_TIMEOUT_SECONDS = 5;

  /** Peer ID generated once per session and used for trackers, handshakes and metadata fetches. */
  private final byte[] peerId = FormatUtils.generatePeerId();

  /** Peers that completed the handshake and are connected right now (inbound and outbound). */
  private final Set<InetSocketAddress> handshakenPeers = ConcurrentHashMap.newKeySet();


  /**
   * Create a torrent session.
   *
   * @param input     .torrent file path or magnet URI
   * @param outputDir output directory
   * @param config    configuration
   * @param logger    logger instance
   */
  public TorrentSession(URI input, Path outputDir, Config config, Logger logger) {
    this(input, outputDir, config, logger, PeriodicRunner.system());
  }

  /**
   * Create a session with an injectable timer for the 10 second unchoke round.
   *
   * @param input       .torrent file path or magnet URI
   * @param outputDir   output directory
   * @param config      configuration
   * @param logger      logger instance
   * @param chokeTimer  runs the choking round periodically
   */
  public TorrentSession(URI input, Path outputDir, Config config, Logger logger,
      PeriodicRunner chokeTimer) {
    this.input = input;
    this.outputDir = outputDir;
    this.config = config;
    this.logger = logger;
    this.chokeTimer = chokeTimer;
  }

  private final Map<Integer, com.example.jtorrent.storage.FilePriority> filePriorities =
      new java.util.concurrent.ConcurrentHashMap<>();
  private static final long PEX_ROUND_MILLIS = 60_000;
  private static final int LOCAL_PEX_ID = 1;
  private static final int LOCAL_METADATA_ID = 2;
  private static final int LOCAL_HOLEPUNCH_ID = 3;
  private static final int MAX_PEX_PEERS = 50;
  private volatile Runnable cancelPexTimer = () -> { };
  private volatile Runnable cancelDhtAnnounceTimer = () -> { };
  /** How often a torrent is announced in the DHT again (nodes forget announcements after about two hours). */
  static final long DHT_ANNOUNCE_MILLIS = 30 * 60 * 1000L;
  private static final int MAX_LOCAL_PEERS = 64;
  private final java.util.Set<InetSocketAddress> localPeers = ConcurrentHashMap.newKeySet();
  private final AtomicBoolean localPeersArrived = new AtomicBoolean();
  private volatile Runnable cancelKeepAliveTimer = () -> { };
  private volatile java.util.function.LongSupplier clock = System::currentTimeMillis;
  private static final long KEEP_ALIVE_ROUND_MILLIS = 30_000;
  private final java.util.Map<PeerConnection, PexPeer> pexPeers = new ConcurrentHashMap<>();
  private final Set<InetSocketAddress> pexQueued = ConcurrentHashMap.newKeySet();

  /** What we know of a peer's peer exchange: the id it wants ut_pex under, its listening address and what we told it. */
  private static final class PexPeer {
    volatile int remoteId;
    volatile int remoteMetadataId;
    volatile int remoteHolepunchId;
    final java.util.concurrent.atomic.AtomicInteger metadataRequests = new java.util.concurrent.atomic.AtomicInteger();
    volatile InetSocketAddress listenAddress;
    final Set<InetSocketAddress> sent = ConcurrentHashMap.newKeySet();
  }

  private final PeriodicRunner chokeTimer;
  private volatile Runnable cancelChokeTimer = () -> { };
  private static final long CHOKE_ROUND_MILLIS = 10_000;
  private final java.util.concurrent.CountDownLatch stopSignal = new java.util.concurrent.CountDownLatch(1);

  private volatile boolean startEntered;
  private final java.util.concurrent.CountDownLatch startReturned = new java.util.concurrent.CountDownLatch(1);

  /**
   * Wait for {@link #start()} to have returned. A session that is stopped in the middle of its start goes on until it
   * notices, and may still create files; whoever deletes the session's files waits for this first.
   *
   * @param timeout how long to wait at most
   * @param unit the unit of the timeout
   * @return true if the start has returned or never began, false if it is still running
   * @throws InterruptedException if the waiting thread is interrupted
   */
  public boolean awaitStartFinished(long timeout, java.util.concurrent.TimeUnit unit) throws InterruptedException {
    return !startEntered || startReturned.await(timeout, unit);
  }

  /**
   * Start the download session (blocking until complete or interrupted).
   *
   * @throws Exception if session fails to start
   */
  public void start() throws Exception {
    if (!running.compareAndSet(false, true)) {
      throw new IllegalStateException("Session already running");
    }
    startEntered = true;

    try {
      logger.info("Starting torrent session");
      logger.info("Input: %s", input);
      logger.info("Output: %s", outputDir);

      // Create output directory
      Files.createDirectories(outputDir);
      Files.createDirectories(Paths.get(config.getStateDirectory()));

      // Load or create torrent metadata
      if (input.toString().startsWith("magnet:")) {
        logger.info("Loading magnet link...");
        loadMagnetLink();
      } else {
        logger.info("Loading torrent file...");
        loadTorrentFile();
      }

      if (holdForSelection) {
        logger.info("Waiting for the choice of files (%d files)", torrentFile.files().size());
        awaitingSelection = true;
        try {
          selectionConfirmed.get();
        } finally {
          awaitingSelection = false;
        }
        if (!running.get()) {
          return;
        }
      }

      // Initialize state
      Path stateFile = Paths.get(config.getStateDirectory(),
          bytesToHex(torrentFile.infoHash()) + ".state");
      boolean hadState = Files.exists(stateFile);
      if (hadState) {
        logger.info("Loading existing download state");
        downloadState = DownloadState.load(stateFile);
      } else {
        logger.info("Creating new download state");
        downloadState = new DownloadState(
            torrentFile.infoHash(),
            torrentFile.name(),
            torrentFile.totalLength(),
            torrentFile.pieces().size());
      }

      if (!running.get()) {
        return; // stopped while the state was loading: no files are made for a session that is gone
      }
      contentDir = chooseContentDir();
      boolean payloadToAdopt = !hadState && payloadOnDisk(contentDir);
      checkDiskSpace(contentDir);

      // Initialize components
      initializeComponents();
      if (payloadToAdopt) {
        adoptExistingPayload();
      }

      // Start DHT if enabled
      if (config.isDhtEnabled() && dhtNode != null) {
        logger.info("Starting DHT node on port %d", config.getDhtPort());
        // The join takes many seconds (pings, then a lookup of our own id); nothing waits for it: the peer lookups
        // start from the first node that answers (DhtNode.awaitFirstContact), and the announce follows the join.
        DhtNode joining = dhtNode;
        Thread.ofVirtual().name("dht-bootstrap").start(() -> {
          bootstrapDht(joining);
          announceToDht();
        });
        cancelDhtAnnounceTimer = chokeTimer.schedule(DHT_ANNOUNCE_MILLIS, this::announceToDht);
      }

      // Start TUI
      if (tui != null) {
        tui.setTorrentInfo(torrentFile.name(), torrentFile.totalLength());
        tui.start();
      }

      // Start state saver
      startStateSaver();

      // The download itself runs on the worker threads started by initializeComponents
      logger.info("Download session started");
      logger.info("Torrent: %s", torrentFile.name());
      logger.info("Size: %d bytes", torrentFile.totalLength());
      logger.info("Pieces: %d", torrentFile.pieces().size());

      // Wait for completion or interruption
      waitForCompletion();

      if (pieceManager != null && pieceManager.isComplete()) {
        completed.set(true);
        logger.info("Download session completed");
        if (config.isSeedAfterComplete() && running.get()) {
          seedUntilStopped();
        }
      }

    } finally {
      stop();
      startReturned.countDown();
    }
  }

  /**
   * The UDP port the DHT node is bound to.
   *
   * @return the port, 0 when this session has no DHT node
   */
  public int getDhtPort() {
    DhtNode node = dhtNode;
    return node == null ? 0 : node.getPort();
  }

  /**
   * How many DHT nodes this session has created (1 after start, more after each restart).
   *
   * @return the count
   */
  public int getDhtGeneration() {
    return dhtGeneration.get();
  }

  /**
   * Blocks that arrived a second time (endgame duplicates, retransmissions) and were thrown away unwritten.
   *
   * @return count
   */
  public long getDuplicateBlocksDiscarded() {
    return duplicateBlocks.get();
  }

  /**
   * Addresses the DHT node has heard from (its working routing nodes).
   *
   * @return nodes, empty without a DHT node
   */
  public List<InetSocketAddress> getDhtWorkingNodes() {
    DhtNode node = dhtNode;
    return node == null ? List.of() : node.getWorkingNodes();
  }

  private final java.util.concurrent.atomic.AtomicLong unchokesReceived = new java.util.concurrent.atomic.AtomicLong();
  private final java.util.concurrent.atomic.AtomicLong peersAskedToUnchoke = new java.util.concurrent.atomic.AtomicLong();
  private volatile double peakUploadRate;
  private volatile PeerWindows peerWindows;

  private void recordUnchokedByPeer(InetSocketAddress peer) {
    unchokesReceived.incrementAndGet();
    com.example.jtorrent.perf.Timeline.shared().mark("unchoked-us", peer.toString(), 0);
  }

  /**
   * How many times a peer has unchoked us (the peer chose to send us data).
   *
   * @return count since the session started
   */
  public long getUnchokesReceived() {
    return unchokesReceived.get();
  }
  private volatile BlockWriter blockWriter;
  private volatile ExecutorService hashPool;
  private volatile List<String> dhtBootstrapUsed = List.of();
  private final java.util.concurrent.atomic.AtomicLong duplicateBlocks = new java.util.concurrent.atomic.AtomicLong();

  private void bootstrapDht(DhtNode node) {
    List<String> configured = config.getDhtBootstrapNodes();
    List<InetSocketAddress> bootstrapNodes = new ArrayList<>();
    for (String entry : configured) {
      try {
        int colon = entry.lastIndexOf(':');
        bootstrapNodes.add(new InetSocketAddress(entry.substring(0, colon),
            Integer.parseInt(entry.substring(colon + 1).trim())));
      } catch (RuntimeException e) {
        logger.warn("Ignoring DHT bootstrap node '%s': %s", entry, e.getMessage());
      }
    }
    dhtBootstrapUsed = configured;
    node.bootstrap(bootstrapNodes);
  }

  /**
   * Follow the DHT settings of the configuration: close the node when DHT is switched off, start one when it is switched
   * on, and restart it (new port, new bootstrap nodes) when the port or the bootstrap nodes changed. Does nothing when
   * nothing changed.
   */
  public synchronized void applyDhtSettings() {
    if (!running.get() || pieceManager == null) {
      return;
    }
    DhtNode current = dhtNode;
    if (!config.isDhtEnabled()) {
      if (current != null) {
        dhtNode = null;
        current.close();
        logger.info("DHT switched off");
      }
      return;
    }
    if (current != null && current.getPort() == config.getDhtPort()
        && dhtBootstrapUsed.equals(config.getDhtBootstrapNodes())) {
      return;
    }
    if (current != null) {
      dhtNode = null;
      current.close();
    }
    try {
      DhtNode replacement = new DhtNode(dhtSettings());
      dhtNode = replacement;
      dhtGeneration.incrementAndGet();
      logger.info("Restarted the DHT node on port %d", replacement.getPort());
      bootstrapDht(replacement);
    } catch (Exception e) {
      logger.warn("Failed to restart the DHT node: %s", e.getMessage());
    }
  }

  /** DHT environment: the session's periodic runner and a state file next to the download state. */
  private com.example.jtorrent.dht.DhtSettings dhtSettings() {
    com.example.jtorrent.dht.DhtSettings settings = com.example.jtorrent.dht.DhtSettings.onPort(config.getDhtPort())
        .timer(chokeTimer)
        .stateFile(Paths.get(config.getStateDirectory(), "dht.state"));
    com.example.jtorrent.utp.UdpPort port = udpPort();
    if (port != null && port.localPort() == config.getDhtPort()) {
      settings.sharing(port); // BEP 29: uTP and the DHT on one socket
    }
    return settings;
  }

  /**
   * Keep the listener and upload path running until the session is stopped. Requests have
   * stopped (the download workers are gone); the choking round now unchokes by upload rate.
   */
  private void seedUntilStopped() {
    if (downloadState != null) {
      changeStatus(DownloadState.DownloadStatus.SEEDING);
    }
    logger.info("Seeding %s until stopped", torrentFile.name());
    try {
      stopSignal.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Stop the download session.
   */
  public void stop() {
    if (running.compareAndSet(true, false)) {
      logger.info("Stopping torrent session");
      selectionConfirmed.complete(null);
      cancelChokeTimer.run();
      cancelPexTimer.run();
      cancelDhtAnnounceTimer.run();
      cancelKeepAliveTimer.run();
      stopSignal.countDown();

      // Stop TUI
      if (tui != null) {
        tui.stop();
      }

      // Stop our own incoming peer listener (a shared one belongs to the manager)
      if (ownListener != null) {
        ownListener.close();
        ownListener = null;
      }
      if (ownUdpPort != null) {
        ownUdpPort.close();
        ownUdpPort = null;
      }

      // Shutdown connection manager (closes all peer connections)
      if (connectionManager != null) {
        if (sharedLimits) {
          if (torrentFile != null) {
            connectionManager.removeTorrent(bytesToHex(torrentFile.infoHash()));
          }
        } else {
          connectionManager.shutdown();
        }
      }

      // Save state
      if (downloadState != null) {
        try {
          Path stateFile = Paths.get(config.getStateDirectory(),
              downloadState.getStateFileName());
          syncUploadedBytes();
          downloadState.save(stateFile);
          logger.info("Saved download state");
        } catch (IOException e) {
          logger.error("Failed to save download state", e);
        }
      }

      // Tell the trackers we are leaving (carries the final uploaded/downloaded/left figures)
      announceStopped();

      // Close DHT
      if (dhtNode != null) {
        try {
          dhtNode.close();
        } catch (Exception e) {
          logger.error("Failed to close DHT node", e);
        }
      }

      // Write what is still queued and let the pieces being hashed finish, before the files close
      BlockWriter writer = blockWriter;
      if (writer != null) {
        writer.close();
      }
      ExecutorService hashers = hashPool;
      if (hashers != null) {
        hashers.shutdown();
        try {
          hashers.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }

      // Close disk manager
      if (diskManager != null) {
        try {
          diskManager.closeForGood();
        } catch (IOException e) {
          logger.error("Failed to close disk manager", e);
        }
      }

      // Interrupt state saver
      if (stateSaverThread != null) {
        stateSaverThread.interrupt();
      }

      logger.info("Torrent session stopped");
    }
  }

  /**
   * Load magnet link and resolve metadata.
   */
  private void loadMagnetLink() throws Exception {
    MagnetLink magnet = MagnetLink.parse(input.toString());
    logger.info("Magnet link parsed");
    if (magnet.getDisplayName() != null) {
      logger.info("Name: %s", magnet.getDisplayName());
    }
    logger.info("Info hash: %s", magnet.getInfoHashHex());

    // Discover peers from trackers and DHT
    logger.info("Discovering peers for metadata exchange...");
    Set<InetSocketAddress> peers = new LinkedHashSet<>();

    // Start DHT if enabled (never for a private share: its info hash is told to nobody but the sender)
    if (config.isDhtEnabled() && !privateShare) {
      logger.info("Starting DHT for peer discovery...");
      dhtNode = new DhtNode(dhtSettings());
      bootstrapDht(dhtNode);

      // Wait for DHT to bootstrap
      logger.info("Waiting for DHT to bootstrap...");
      Thread.sleep(3000);

      // Query DHT for peers
      try {
        List<InetSocketAddress> dhtPeers = dhtNode.getPeers(magnet.getInfoHash());
        peers.addAll(dhtPeers);
        logger.info("Found %d peer(s) from DHT", dhtPeers.size());
      } catch (Exception e) {
        logger.warn("DHT peer discovery failed: %s", e.getMessage());
      }
    }

    // Fallback trackers for robust peer discovery
    List<String> fallbackTrackers = this.fallbackTrackers ? getFallbackTrackers() : List.of();

    // Merge magnet trackers with fallback trackers (preserving order, no
    // duplicates)
    Set<String> allTrackers = new LinkedHashSet<>();
    allTrackers.addAll(magnet.getTrackers());
    allTrackers.addAll(fallbackTrackers);
    List<String> trackers = new ArrayList<>(allTrackers);

    if (!trackers.isEmpty()) {
      logger.info(
          "Starting parallel tracker announces for %d tracker(s) "
              + "(%d from magnet + %d fallback)...",
          trackers.size(), magnet.getTrackers().size(), fallbackTrackers.size());

      // Thread-safe peer collection
      Set<InetSocketAddress> trackerPeers = ConcurrentHashMap.newKeySet();

      // Create thread pool for parallel tracker queries
      ExecutorService executor = Executors.newFixedThreadPool(Math.min(trackers.size(), 4));
      List<Future<Void>> futures = new ArrayList<>();

      // Submit all tracker queries in parallel
      for (String trackerUrl : trackers) {
        Future<Void> future = executor.submit(new Callable<Void>() {
          @Override
          public Void call() {
            try {
              // For magnet links, we don't have metadata yet, so use left=0 (metadata only
              // mode)
              // No metadata yet: figures are zero while we only look for peers
              List<PeerEndpoint> result = queryTracker(trackerUrl, magnet.getInfoHash(), false);

              if (!result.isEmpty()) {
                for (PeerEndpoint peer : result) {
                  trackerPeers.add(peer.address());
                }
                logger.info("Tracker %s responded with %d peer(s)", trackerUrl, result.size());
              }
            } catch (Exception e) {
              logger.warn("Tracker %s timed out or failed (ignored): %s", trackerUrl, e.getMessage());
            }
            return null;
          }
        });
        futures.add(future);
      }

      // Poll futures with early proceed logic - proceed as soon as we have ANY peers
      long startTime = System.currentTimeMillis();
      long maxWaitTime = 10000; // Max 10 seconds total wait for all trackers

      while (trackerPeers.isEmpty() && System.currentTimeMillis() - startTime < maxWaitTime) {
        // Check if any tracker has responded
        boolean allDone = true;
        for (Future<Void> future : futures) {
          if (!future.isDone()) {
            allDone = false;
          }
        }

        if (allDone) {
          break; // All trackers finished (success or failure)
        }

        // Small sleep to avoid busy-waiting
        try {
          Thread.sleep(100);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }

      // Add discovered peers to main peer set
      peers.addAll(trackerPeers);

      // Cancel remaining tracker tasks if we have peers
      if (!trackerPeers.isEmpty()) {
        logger.info("Proceeding with metadata exchange using %d discovered peer(s)...", trackerPeers.size());
        for (Future<Void> future : futures) {
          future.cancel(true);
        }
      }

      // Shutdown executor
      executor.shutdownNow();
      try {
        executor.awaitTermination(1, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }

    logger.info("Peers discovered for metadata: %d (plus %d from the link)", peers.size(), initialPeers.size());
    metadataPeers = List.copyOf(peers);

    // Fetch metadata using BEP-9
    logger.info("Starting metadata exchange via BEP-9 (ut_metadata)...");
    MetadataFetcher fetcher = new MetadataFetcher(magnet.getInfoHash(), getPeerId(), config, logger);
    fetcher.useTransports(transports());
    fetcher.useIdentity(identity());
    if (linkSender != null) {
      com.example.jtorrent.identity.NodeIdentity me = identity();
      if (me == null) {
        throw new IOException("No node identity to open an encrypted connection to the sender with");
      }
      fetcher.useNoise(me, linkSender, initialPeers);
    }

    byte[] metadata = null;
    IOException lastFailure = null;
    for (int attempt = 0; metadata == null && attempt <= metadataRetries && running.get(); attempt++) {
      if (attempt > 0) {
        logger.info("Metadata fetch failed, trying again in %d ms (attempt %d of %d)", metadataRetryDelayMillis,
            attempt, metadataRetries);
        try {
          awaitLocalPeer(metadataRetryDelayMillis);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
      localPeersArrived.set(false);
      List<InetSocketAddress> candidates = new ArrayList<>(withoutBanned(dialOrder(initialPeers, localPeers, peers)));
      if (candidates.isEmpty()) {
        lastFailure = new IOException("No peers found for metadata exchange. "
            + "Cannot download magnet link without peers.");
        continue;
      }
      try {
        metadata = fetcher.fetchMetadata(candidates);
      } catch (IOException e) {
        lastFailure = e;
      }
    }
    if (metadata == null && linkSender != null && senderPaths == null) {
      throw new IOException("Can't reach the sender at " + initialPeers + ": it did not answer, and the link names no "
          + "relay to connect through. A relay is needed when the sender is behind a carrier-grade NAT or a firewall: "
          + "ask the sender for a link made while a relay is configured (\"relays\" in config.json).", lastFailure);
    }
    if (metadata == null) {
      throw new IOException("Failed to fetch metadata from peers: "
          + (lastFailure == null ? "stopped" : lastFailure.getMessage()), lastFailure);
    }

    logger.info("Metadata successfully fetched (%d bytes)", metadata.length);

    // Parse metadata as torrent file
    logger.info("Parsing metadata...");
    try {
      // Metadata from BEP-9 is just the raw "info" dictionary
      // We need to wrap it in a proper torrent structure: {"info": <metadata>}
      // Convert tracker strings to URIs
      List<URI> trackerUris = new ArrayList<>();
      for (String tracker : magnet.getTrackers()) {
        try {
          trackerUris.add(new URI(tracker));
        } catch (Exception e) {
          logger.warn("Invalid tracker URI: %s", tracker);
        }
      }
      torrentFile = TorrentFile.parseInfoDict(metadata, trackerUris);
      logger.info("Torrent metadata loaded: %s", torrentFile.name());
      logger.info("Total size: %d bytes", torrentFile.totalLength());
      logger.info("Pieces: %d", torrentFile.pieces().size());
    } catch (BencodeException e) {
      throw new IOException("Failed to parse metadata: " + e.getMessage(), e);
    }
  }

  /**
   * Load torrent file.
   */
  private void loadTorrentFile() throws IOException, BencodeException {
    // Convert URI to Path properly for Windows compatibility
    Path torrentPath;
    if (input.getScheme() != null && input.getScheme().equals("file")) {
      torrentPath = Path.of(input);
    } else {
      torrentPath = Paths.get(input.getPath());
    }

    if (!Files.exists(torrentPath)) {
      throw new IOException("Torrent file not found: " + torrentPath);
    }

    torrentFile = TorrentFile.parse(torrentPath.toFile());
    logger.info("Loaded torrent: %s", torrentFile.name());
    logger.info("Announce URL: %s", torrentFile.primaryAnnounce());
  }

  /**
   * Initialize download components.
   */
  /**
   * Use the application-wide bandwidth limiter and connection manager, so caps and connection limits apply across
   * every torrent. Call before {@link #start()}.
   *
   * @param limiter shared bandwidth limiter
   * @param manager shared connection manager
   */
  /**
   * The limiter applied to this session's peer connections (created from the config unless shared).
   *
   * @return limiter, or null before the session has been initialised
   */
  public BandwidthLimiter getBandwidthLimiter() {
    return bandwidthLimiter;
  }

  /**
   * Close the connection to one peer (outbound or inbound) and return its outstanding block requests to the pool, so
   * other peers can be asked for those blocks. The peer may be dialled again later unless it is banned.
   *
   * @param address the peer's address as listed in the peer table
   * @return true if a connection to that address existed
   */
  /**
   * Use another time source for the keep-alive round (tests inject a fake clock). Call before {@link #start}.
   *
   * @param clock milliseconds
   */
  public void useClock(java.util.function.LongSupplier clock) {
    this.clock = clock;
  }

  /** One keep-alive round: ping connections we have been quiet on, drop the ones that went silent. */
  private void runKeepAliveRound() {
    List<KeepAliveManager.Link> links = new ArrayList<>();
    for (ActivePeer peer : activePeers.values()) {
      links.add(linkTo(peer));
    }
    for (ActivePeer peer : inboundPeers.values()) {
      links.add(linkTo(peer));
    }
    new KeepAliveManager(clock, KeepAliveManager.KEEP_ALIVE_AFTER_MS, config.getPeerTimeoutSeconds() * 1000L)
        .tick(links);
  }

  private KeepAliveManager.Link linkTo(ActivePeer peer) {
    return new KeepAliveManager.Link() {
      @Override
      public InetSocketAddress address() {
        return peer.getAddress();
      }

      @Override
      public long lastSentAt() {
        return peer.getConnection().getLastSentAt();
      }

      @Override
      public long lastReceivedAt() {
        return peer.getConnection().getLastReceivedAt();
      }

      @Override
      public void sendKeepAlive() throws IOException {
        peer.getConnection().sendKeepAlive();
      }

      @Override
      public void drop() {
        disconnectPeer(peer.getAddress());
      }
    };
  }

  public boolean disconnectPeer(InetSocketAddress address) {
    ActivePeer peer = activePeers.get(address);
    if (peer == null) {
      peer = inboundPeers.get(address);
    }
    if (peer == null) {
      return false;
    }
    try {
      peer.getConnection().close();
    } catch (Exception e) {
      logger.debug("Error closing peer %s: %s", address, e.getMessage());
    }
    if (requestTracker != null) {
      int returned = requestTracker.cancelPeerRequests(address);
      logger.info("Disconnected peer %s, %d outstanding block request(s) returned to the pool", address, returned);
    }
    return true;
  }

  /**
   * Ban an IP address: add it to the ban list (which every session sharing the list honours and which is saved to
   * disk), then disconnect every connection of this session from that address.
   *
   * @param ip IPv4 or IPv6 literal
   * @return number of connections closed
   */
  public int banPeer(String ip) {
    banlist().banIP(ip);
    java.net.InetAddress banned;
    try {
      banned = java.net.InetAddress.getByName(ip);
    } catch (java.net.UnknownHostException e) {
      return 0;
    }
    List<InetSocketAddress> matching = new ArrayList<>();
    for (InetSocketAddress address : activePeers.keySet()) {
      if (banned.equals(address.getAddress())) {
        matching.add(address);
      }
    }
    for (InetSocketAddress address : inboundPeers.keySet()) {
      if (banned.equals(address.getAddress())) {
        matching.add(address);
      }
    }
    int closed = 0;
    for (InetSocketAddress address : matching) {
      if (disconnectPeer(address)) {
        closed++;
      }
    }
    return closed;
  }

  /**
   * Use a specific ban list (default: the one shared by everything with this state directory). Call before start.
   *
   * @param banlist the ban list
   */
  public void setBanlist(IPBanlistManager banlist) {
    this.banlist = banlist;
  }

  private synchronized IPBanlistManager banlist() {
    if (banlist == null) {
      banlist = IPBanlistManager.forConfig(config);
    }
    return banlist;
  }

  private boolean isBanned(InetSocketAddress address) {
    return address.getAddress() != null && banlist().isBanned(address.getAddress());
  }

  /** Drop banned addresses from tracker, DHT or peer-exchange results. */
  Set<InetSocketAddress> withoutBanned(java.util.Collection<InetSocketAddress> peers) {
    Set<InetSocketAddress> kept = new LinkedHashSet<>();
    for (InetSocketAddress peer : peers) {
      if (isBanned(peer)) {
        logger.debug("Dropping banned peer %s from discovery results", peer);
      } else {
        kept.add(peer);
      }
    }
    return kept;
  }

  /**
   * What this session's DHT node knows.
   *
   * @return node and peer counts, or null when the session has no DHT node
   */
  public com.example.jtorrent.dht.DhtNode.Stats getDhtStats() {
    com.example.jtorrent.dht.DhtNode node = dhtNode;
    return node == null ? null : node.stats();
  }

  /**
   * Block requests sent to peers and not yet answered.
   *
   * @return outstanding requests
   */
  public int getPendingRequestCount() {
    BlockRequestTracker tracker = requestTracker;
    return tracker == null ? 0 : tracker.getTotalRequestCount();
  }

  /**
   * How many block requests are outstanding to each connected peer (for benchmarks).
   *
   * @return one count per peer that has any
   */
  public List<Integer> requestDepths() {
    BlockRequestTracker tracker = requestTracker;
    List<Integer> depths = new ArrayList<>();
    if (tracker == null) {
      return depths;
    }
    for (ActivePeer peer : getActivePeersSnapshot()) {
      int depth = tracker.getRequestCount(peer.getAddress());
      if (depth > 0) {
        depths.add(depth);
      }
    }
    return depths;
  }

  BlockRequestTracker requestTracker() {
    return requestTracker;
  }

  /**
   * This download as a source for streaming: its metadata, piece completion, bytes on disk and piece priority.
   *
   * @return stream source
   */
  public com.example.jtorrent.streaming.StreamSource asStreamSource() {
    return new com.example.jtorrent.streaming.StreamSource() {
      @Override
      public TorrentFile torrentFile() {
        return torrentFile;
      }

      @Override
      public java.util.concurrent.CompletableFuture<Void> whenPieceComplete(int pieceIndex) {
        PieceManager manager = pieceManager;
        if (manager == null) {
          return java.util.concurrent.CompletableFuture.failedFuture(
              new IllegalStateException("The torrent has not been started"));
        }
        return manager.whenComplete(pieceIndex);
      }

      @Override
      public boolean hasPiece(int pieceIndex) {
        PieceManager manager = pieceManager;
        return manager != null && manager.getPieceState(pieceIndex) == PieceState.COMPLETE;
      }

      @Override
      public byte[] readBlock(int pieceIndex, int offset, int length) throws IOException {
        DiskManager disk = diskManager;
        if (disk == null) {
          throw new IOException("The torrent has not been started");
        }
        return disk.readBlock(pieceIndex, offset, length);
      }

      @Override
      public void prioritize(BitSet pieces) {
        PieceManager manager = pieceManager;
        if (manager != null) {
          manager.setPriorityPieces(pieces);
        }
      }
    };
  }

  /**
   * Pieces currently being fetched first because a stream needs them.
   *
   * @return copy of the priority set (empty when nothing is streaming)
   */
  public BitSet getPriorityPieces() {
    PieceManager manager = pieceManager;
    return manager == null ? new BitSet() : manager.getPriorityPieces();
  }

  /**
   * The configuration this session runs with.
   *
   * @return config
   */
  public Config getConfig() {
    return config;
  }

  /**
   * Choose how much a file of the torrent is wanted. Pieces that belong only to skipped files are never requested and
   * the download is complete without them. The choice is saved with the download state and applies at once.
   * Before the torrent is loaded it is remembered and applied when the session starts.
   *
   * @param fileIndex index of the file in torrent order
   * @param priority new priority
   * @throws IllegalArgumentException if the torrent is known and has no such file
   */
  public void setFilePriority(int fileIndex, com.example.jtorrent.storage.FilePriority priority) {
    TorrentFile torrent = torrentFile;
    if (fileIndex < 0 || (torrent != null && fileIndex >= torrent.files().size())) {
      throw new IllegalArgumentException("The torrent has no file " + fileIndex);
    }
    filePriorities.put(fileIndex, priority);
    DownloadState state = downloadState;
    if (state != null) {
      state.setFilePriority(fileIndex, priority.level());
      saveStateQuietly();
    }
    applyFilePriorities();
  }

  /**
   * The priority of a file of the torrent.
   *
   * @param fileIndex index of the file in torrent order
   * @return its priority (normal when never changed)
   */
  public com.example.jtorrent.storage.FilePriority getFilePriority(int fileIndex) {
    com.example.jtorrent.storage.FilePriority chosen = filePriorities.get(fileIndex);
    if (chosen != null) {
      return chosen;
    }
    DownloadState state = downloadState;
    return state == null ? com.example.jtorrent.storage.FilePriority.NORMAL
        : com.example.jtorrent.storage.FilePriority.fromLevel(state.getFilePriority(fileIndex));
  }

  private void saveStateQuietly() {
    TorrentFile torrent = torrentFile;
    DownloadState state = downloadState;
    if (torrent == null || state == null) {
      return;
    }
    try {
      state.save(Paths.get(config.getStateDirectory(), bytesToHex(torrent.infoHash()) + ".state"));
    } catch (IOException e) {
      logger.warn("Could not save the file priorities: %s", e.getMessage());
    }
  }

  /** Merge priorities chosen before start into the state, adopt the saved ones, and tell the piece manager. */
  private void restoreFilePriorities() {
    for (Map.Entry<Integer, com.example.jtorrent.storage.FilePriority> entry : filePriorities.entrySet()) {
      downloadState.setFilePriority(entry.getKey(), entry.getValue().level());
    }
    for (int i = 0; i < torrentFile.files().size(); i++) {
      filePriorities.putIfAbsent(i, com.example.jtorrent.storage.FilePriority.fromLevel(
          downloadState.getFilePriority(i)));
    }
    applyFilePriorities();
  }

  private void applyFilePriorities() {
    TorrentFile torrent = torrentFile;
    PieceManager pieces = pieceManager;
    if (torrent == null || pieces == null) {
      return;
    }
    int files = torrent.files().size();
    com.example.jtorrent.storage.FilePriority[] priorities = new com.example.jtorrent.storage.FilePriority[files];
    for (int i = 0; i < files; i++) {
      priorities[i] = getFilePriority(i);
    }
    pieces.setPieceLevels(com.example.jtorrent.storage.FilePieceMap.pieceLevels(torrent, priorities));
  }

  /**
   * How many downloaded pieces failed their hash check since the session was created.
   *
   * @return failure count
   */
  public int getVerificationFailures() {
    return verificationFailures.get();
  }

  private boolean pexAllowed() {
    TorrentFile torrent = torrentFile;
    return config.isPexEnabled() && torrent != null && !privateDiscovery();
  }

  /**
   * Start the extension protocol with a peer that supports it: tell it which extensions we speak (ut_pex unless the
   * torrent is private or peer exchange is switched off) and the port we listen on.
   *
   * @param peer the connection
   * @param listenAddress where the peer listens, if we dialled it; null for an incoming connection
   */
  private void beginExtensions(PeerConnection peer, InetSocketAddress listenAddress) {
    if (!peer.peerSupportsExtensions()) {
      return;
    }
    PexPeer state = pexPeers.computeIfAbsent(peer, p -> new PexPeer());
    if (listenAddress != null) {
      state.listenAddress = listenAddress;
    }
    java.util.Map<String, Integer> extensions = new java.util.HashMap<>();
    if (pexAllowed()) {
      extensions.put(com.example.jtorrent.peer.UtPex.NAME, LOCAL_PEX_ID);
    }
    com.example.jtorrent.peer.MetadataServer metadata = metadataServer();
    if (metadata != null) {
      extensions.put("ut_metadata", LOCAL_METADATA_ID);
    }
    if (holepunchAllowed()) {
      extensions.put(com.example.jtorrent.holepunch.HolepunchMessage.NAME, LOCAL_HOLEPUNCH_ID);
    }
    try {
      com.example.jtorrent.identity.NodeIdentity me = identity();
      peer.send(com.example.jtorrent.peer.ExtendedMessage
          .createHandshake(extensions, metadata == null ? 0 : metadata.size(),
              config.getPort() > 0 ? config.getPort() : 6881,
              me == null || torrentFile == null || privateDiscovery() ? null : bytesToHex(me.nodeId())).toMessage());
    } catch (IOException e) {
      logger.warn("Could not send the extended handshake: %s", e.getMessage());
    }
  }

  /** Serves BEP 9 metadata once the torrent is known; a private torrent's metadata is not served (BEP 27). */
  private com.example.jtorrent.peer.MetadataServer metadataServer() {
    TorrentFile torrent = torrentFile;
    if (torrent == null || (torrent.isPrivate() && !privateShare)) {
      return null;
    }
    return new com.example.jtorrent.peer.MetadataServer(torrent.infoBytes());
  }

  /** React to an extension message: the peer's extended handshake, a ut_pex message or a metadata request. */
  private void handleExtended(PeerConnection peer, InetSocketAddress remote,
      Message message) {
    com.example.jtorrent.peer.ExtendedMessage extended;
    try {
      extended = com.example.jtorrent.peer.ExtendedMessage.fromMessage(message);
    } catch (IllegalArgumentException e) {
      return;
    }
    PexPeer state = pexPeers.computeIfAbsent(peer, p -> new PexPeer());
    try {
      if (extended.getExtensionId() == com.example.jtorrent.peer.ExtendedMessage.HANDSHAKE_ID) {
        java.util.Map<String, Object> handshake = extended.parseHandshake();
        if (handshake.get("m") instanceof java.util.Map<?, ?> m
            && m.get(com.example.jtorrent.peer.UtPex.NAME) instanceof Long id && id > 0 && id < 256) {
          state.remoteId = id.intValue();
        }
        if (handshake.get("m") instanceof java.util.Map<?, ?> m
            && m.get("ut_metadata") instanceof Long id && id > 0 && id < 256) {
          state.remoteMetadataId = id.intValue();
        }
        if (handshake.get("m") instanceof java.util.Map<?, ?> m
            && m.get(com.example.jtorrent.holepunch.HolepunchMessage.NAME) instanceof Long id && id > 0 && id < 256) {
          state.remoteHolepunchId = id.intValue();
        }
        if (handshake.get("reqq") instanceof Long reqq && peerWindows != null) {
          peerWindows.setPeerQueueLimit(remote, (int) Math.min(reqq, Integer.MAX_VALUE));
        }
        if (state.listenAddress == null && handshake.get("p") instanceof Long port && port > 0 && port < 65536
            && remote.getAddress() != null) {
          state.listenAddress = new InetSocketAddress(remote.getAddress(), port.intValue());
        }
        learnNodeId(peer, remote, state, handshake.get(com.example.jtorrent.peer.ExtendedMessage.NODE_ID_KEY));
      } else if (extended.getExtensionId() == LOCAL_METADATA_ID) {
        answerMetadataRequest(peer, state, extended);
      } else if (extended.getExtensionId() == LOCAL_PEX_ID && pexAllowed()) {
        onPexPeers(com.example.jtorrent.peer.UtPex.decode(extended.getPayload()), remote, peer);
      } else if (extended.getExtensionId() == LOCAL_HOLEPUNCH_ID && holepunchAllowed()) {
        onHolepunch(peer, state, extended);
      }
    } catch (Exception e) {
      logger.warn("Ignoring a bad extension message from %s: %s", remote, e.getMessage());
    }
  }

  private static byte[] hexToBytes(String text) {
    byte[] out = new byte[text.length() / 2];
    for (int i = 0; i < out.length; i++) {
      out[i] = (byte) Integer.parseInt(text.substring(2 * i, 2 * i + 2), 16);
    }
    return out;
  }

  /** The NodeIds peers told us in their extension handshake, by the address they listen at. */
  private final java.util.Map<InetSocketAddress, byte[]> peerNodes = new ConcurrentHashMap<>();
  /** Addresses where a Noise connection to a node that named itself did not work: they are dialled as before. */
  private final Set<InetSocketAddress> noiseRefused = ConcurrentHashMap.newKeySet();

  /**
   * A peer that names itself in its extension handshake is a PeerNexus node: a plaintext or MSE connection to it that
   * we dialled is closed and made again over Noise, which proves the node is who it says it is. This is how peers found
   * through LAN discovery, the DHT or peer exchange (whose addresses carry no NodeId) end up on Noise too.
   */
  private void learnNodeId(PeerConnection peer, InetSocketAddress remote, PexPeer state, Object value) {
    String text = value instanceof byte[] bytes ? new String(bytes, java.nio.charset.StandardCharsets.US_ASCII)
        : value instanceof String string ? string : null;
    if (text == null || text.length() != 64 || peer.isNoise() || state.listenAddress == null) {
      return;
    }
    byte[] nodeId;
    try {
      nodeId = hexToBytes(text);
    } catch (RuntimeException e) {
      return;
    }
    InetSocketAddress at = state.listenAddress;
    if (noiseRefused.contains(at) || isLinkSender(at) || peerNodes.putIfAbsent(at, nodeId) != null) {
      return;
    }
    com.example.jtorrent.identity.NodeIdentity me = identity();
    if (me == null || java.util.Arrays.equals(me.nodeId(), nodeId) || !remote.equals(at)) {
      return; // ourselves, or a connection that came in: its owner dials us again over Noise
    }
    logger.info("%s is a PeerNexus node; reconnecting over Noise", at);
    peer.close();
    Thread.ofVirtual().name("noise-redial").start(() -> downloadFromPeer(at));
  }

  private void answerMetadataRequest(PeerConnection peer, PexPeer state,
      com.example.jtorrent.peer.ExtendedMessage extended) throws Exception {
    com.example.jtorrent.peer.MetadataServer server = metadataServer();
    if (server == null || state.remoteMetadataId <= 0) {
      return;
    }
    com.example.jtorrent.peer.MetadataMessage request =
        com.example.jtorrent.peer.MetadataMessage.fromExtendedMessage(extended);
    com.example.jtorrent.peer.MetadataMessage answer = server.answer(request, state.metadataRequests.getAndIncrement());
    if (answer != null) {
      peer.send(answer.toExtendedMessage(state.remoteMetadataId).toMessage());
    }
  }

  /** Peers a neighbour told us about go through the same checks as tracker peers before they are dialled. */
  private void onPexPeers(com.example.jtorrent.peer.UtPex.Message message, InetSocketAddress from,
      PeerConnection source) {
    int accepted = 0;
    for (InetSocketAddress candidate : message.added()) {
      if (accepted >= MAX_PEX_PEERS) {
        break;
      }
      if (isBanned(candidate) || isOwnListener(candidate) || activePeers.containsKey(candidate)
          || inboundPeers.containsKey(candidate) || !pexQueued.add(candidate)) {
        continue;
      }
      accepted++;
      pexSource.put(candidate, source);
      deferPeer(candidate);
    }
    logger.info("Peer exchange from %s: %d new peer(s) of %d", from, accepted, message.added().size());
  }

  /** Where peers learned through peer exchange were learned from, so a peer that cannot be reached can be asked for. */
  private final java.util.Map<InetSocketAddress, PeerConnection> pexSource = new ConcurrentHashMap<>();
  /** Peers a hole punch was already tried for: one attempt each, so a failure never loops. */
  private final Set<InetSocketAddress> holepunchTried = ConcurrentHashMap.newKeySet();
  private final com.example.jtorrent.holepunch.HolepunchRendezvous rendezvous =
      new com.example.jtorrent.holepunch.HolepunchRendezvous(this::holepunchPeer, this::isKnownPeer);

  /** BEP 55 needs a UDP port to punch from, and, like peer exchange, is not used on a private torrent. */
  private boolean holepunchAllowed() {
    return pexAllowed() && udpPort() != null;
  }

  private boolean isKnownPeer(InetSocketAddress address) {
    return pexSource.containsKey(address) || activePeers.containsKey(address)
        || pexPeers.values().stream().anyMatch(p -> address.equals(p.listenAddress));
  }

  /** The connected peer that listens at an address and speaks ut_holepunch, as the rendezvous logic sees it. */
  private com.example.jtorrent.holepunch.HolepunchRendezvous.Peer holepunchPeer(InetSocketAddress address) {
    for (java.util.Map.Entry<PeerConnection, PexPeer> entry : pexPeers.entrySet()) {
      PeerConnection connection = entry.getKey();
      PexPeer state = entry.getValue();
      if (address.equals(state.listenAddress) && connection.isConnected()) {
        return holepunchAdapter(connection, state);
      }
    }
    return null;
  }

  private com.example.jtorrent.holepunch.HolepunchRendezvous.Peer holepunchAdapter(PeerConnection connection,
      PexPeer state) {
    return new com.example.jtorrent.holepunch.HolepunchRendezvous.Peer() {
      @Override
      public boolean supportsHolepunch() {
        return state.remoteHolepunchId > 0;
      }

      @Override
      public void send(com.example.jtorrent.holepunch.HolepunchMessage message) throws IOException {
        connection.send(new com.example.jtorrent.peer.ExtendedMessage(state.remoteHolepunchId, message.encode())
            .toMessage());
      }
    };
  }

  /** A peer could not be reached: ask the peer that told us about it to introduce us (once). */
  private void askForHolepunch(InetSocketAddress target) {
    PeerConnection source = pexSource.get(target);
    if (source == null || !holepunchAllowed() || !source.isConnected() || !holepunchTried.add(target)) {
      return;
    }
    PexPeer state = pexPeers.get(source);
    if (state == null || state.remoteHolepunchId <= 0) {
      return;
    }
    try {
      holepunchAdapter(source, state).send(new com.example.jtorrent.holepunch.HolepunchMessage(
          com.example.jtorrent.holepunch.HolepunchMessage.RENDEZVOUS, target, 0));
      logger.info("Asked %s to introduce us to %s", source.getRemoteAddress(), target);
    } catch (IOException e) {
      logger.warn("Could not ask for a hole punch to %s: %s", target, e.getMessage());
    }
  }

  /** A ut_holepunch message: a request to introduce two peers (we are the middle one), or the signal to connect. */
  private void onHolepunch(PeerConnection peer, PexPeer state, com.example.jtorrent.peer.ExtendedMessage extended)
      throws IOException {
    java.util.Optional<com.example.jtorrent.holepunch.HolepunchMessage> parsed =
        com.example.jtorrent.holepunch.HolepunchMessage.decode(extended.getPayload());
    if (parsed.isEmpty()) {
      return;
    }
    com.example.jtorrent.holepunch.HolepunchMessage message = parsed.get();
    switch (message.type()) {
      case com.example.jtorrent.holepunch.HolepunchMessage.RENDEZVOUS -> {
        if (state.listenAddress != null) {
          rendezvous.handle(holepunchAdapter(peer, state), state.listenAddress, message);
        }
      }
      case com.example.jtorrent.holepunch.HolepunchMessage.CONNECT -> {
        InetSocketAddress target = message.address();
        if (!isBanned(target) && !isOwnListener(target) && !activePeers.containsKey(target) && running.get()) {
          holepunchTried.add(target);
          logger.info("Introduced to %s: connecting now", target);
          Thread.ofVirtual().name("holepunch-" + target).start(() -> downloadFromPeer(target));
        }
      }
      default -> logger.info("Hole punch to %s failed: error %d", message.address(), message.errorCode());
    }
  }

  private boolean isOwnListener(InetSocketAddress candidate) {
    int port = config.getPort() > 0 ? config.getPort() : 6881;
    java.net.InetAddress address = candidate.getAddress();
    if (candidate.getPort() != port || address == null) {
      return false;
    }
    try {
      return address.isLoopbackAddress() || address.isAnyLocalAddress()
          || java.net.NetworkInterface.getByInetAddress(address) != null;
    } catch (java.net.SocketException e) {
      return false;
    }
  }

  /** One peer exchange round (once a minute): tell each peer that speaks ut_pex what changed since the last one. */
  private void runPexRound() {
    if (!running.get() || !pexAllowed()) {
      return;
    }
    java.util.Map<InetSocketAddress, Integer> current = new java.util.LinkedHashMap<>();
    for (ActivePeer active : activePeers.values()) {
      if (active.isConnected() && !isBanned(active.getAddress())) {
        current.put(active.getAddress(), 0x10 | (active.getConnection().isPeerSeeder() ? 0x02 : 0) | (holepunchAllowed() ? 0x0c : 0));
      }
    }
    for (java.util.Map.Entry<PeerConnection, PexPeer> entry : pexPeers.entrySet()) {
      PeerConnection connection = entry.getKey();
      PexPeer state = entry.getValue();
      if (!connection.isConnected()) {
        pexPeers.remove(connection);
        continue;
      }
      if (state.remoteId == 0) {
        continue;
      }
      List<InetSocketAddress> added = new ArrayList<>();
      List<Integer> flags = new ArrayList<>();
      for (java.util.Map.Entry<InetSocketAddress, Integer> candidate : current.entrySet()) {
        if (added.size() < MAX_PEX_PEERS && !candidate.getKey().equals(state.listenAddress)
            && !state.sent.contains(candidate.getKey())) {
          added.add(candidate.getKey());
          flags.add(candidate.getValue());
        }
      }
      List<InetSocketAddress> dropped = new ArrayList<>();
      for (InetSocketAddress known : state.sent) {
        if (!current.containsKey(known) && dropped.size() < MAX_PEX_PEERS) {
          dropped.add(known);
        }
      }
      if (added.isEmpty() && dropped.isEmpty()) {
        continue;
      }
      try {
        connection.send(new com.example.jtorrent.peer.ExtendedMessage(state.remoteId,
            com.example.jtorrent.peer.UtPex.encode(added, flags, dropped)).toMessage());
        state.sent.addAll(added);
        state.sent.removeAll(dropped);
      } catch (Exception e) {
        logger.warn("Could not send peer exchange: %s", e.getMessage());
      }
    }
  }

  /** Peers that sent blocks of each piece that has not been verified yet. */
  private final java.util.Map<Integer, Set<InetSocketAddress>> pieceContributors = new ConcurrentHashMap<>();

  /** A piece was verified or failed: reward or blame the peers whose blocks it is made of. */
  private void blamePieceContributors(int pieceIndex, boolean valid) {
    Set<InetSocketAddress> contributors = pieceContributors.remove(pieceIndex);
    PeerScoring scoring = connectionManager == null ? null : connectionManager.getPeerScoring();
    if (contributors == null || scoring == null) {
      return;
    }
    for (InetSocketAddress peer : contributors) {
      if (valid) {
        scoring.rewardGoodPiece(peer);
      } else {
        scoring.recordHashFailure(peer, pieceIndex);
      }
    }
  }

  /** A block arrived: tell the other peers it was requested from (endgame) that we no longer want it. */
  private void cancelDuplicateRequests(List<InetSocketAddress> others, int pieceIndex, int offset, int length) {
    for (InetSocketAddress other : others) {
      ActivePeer peer = activePeers.get(other);
      if (peer == null || !peer.isConnected()) {
        continue;
      }
      try {
        peer.getConnection().send(Message.cancel(pieceIndex, offset, length));
      } catch (IOException e) {
        logger.debug("Could not send CANCEL to %s: %s", other, e.getMessage());
      }
    }
  }

  /** Change the status of the download and tell the event bus; nothing happens if it is the status already. */
  private void changeStatus(DownloadState.DownloadStatus status) {
    DownloadState state = downloadState;
    if (state == null) {
      return;
    }
    DownloadState.DownloadStatus old = state.getStatus();
    state.setStatus(status);
    if (old != status && torrentFile != null) {
      com.example.jtorrent.events.EventBus.getInstance().publish(
          new com.example.jtorrent.events.TorrentStateChangedEvent(torrentFile.infoHash(), old, status));
    }
  }

  /**
   * A path to the link's sender opened: say so, drop the relay when a direct path is up (the transfer carries on over
   * the direct one: what the relay had asked for is asked again, and no block is written twice), and, while only the
   * relay is up, keep trying for a direct path in the background.
   */
  private void senderPathUp(InetSocketAddress address, PeerConnection connection) {
    com.example.jtorrent.net.PathKind kind = connection.pathKind();
    publishPathChanged(address, kind);
    if (kind == com.example.jtorrent.net.PathKind.RELAY) {
      startUpgrade();
      return;
    }
    for (ActivePeer other : getActivePeersSnapshot()) {
      InetSocketAddress otherAddress = other.getAddress();
      if (!otherAddress.equals(address) && isLinkSender(otherAddress) && other.getConnection() != null
          && other.getConnection().pathKind() == com.example.jtorrent.net.PathKind.RELAY) {
        logger.info("Moving the transfer from the relay to %s (%s)", address, kind.label());
        other.getConnection().close();
      }
    }
  }

  /** A connection to the sender ended: when it was the last one, dial the relay again at once. */
  private void senderPathDown(InetSocketAddress address) {
    com.example.jtorrent.share.SenderPaths paths = senderPaths;
    if (paths == null || !running.get() || pieceManager == null || pieceManager.isComplete()) {
      return;
    }
    for (ActivePeer other : getActivePeersSnapshot()) {
      if (!other.getAddress().equals(address) && isLinkSender(other.getAddress()) && other.isConnected()) {
        return;
      }
    }
    logger.info("The connection to the sender at %s ended; falling back to the relay", address);
    InetSocketAddress relay = paths.relayAddress();
    Thread.ofVirtual().name("sender-fallback").start(() -> {
      if (running.get() && !activePeers.containsKey(relay)) {
        downloadFromPeer(relay);
      }
    });
  }

  /** While the sender is reached through the relay only, try to open a direct connection now and then. */
  private void startUpgrade() {
    com.example.jtorrent.share.SenderPaths paths = senderPaths;
    if (paths == null || !paths.canPunch() || !upgrading.compareAndSet(false, true)) {
      return;
    }
    Thread.ofVirtual().name("sender-upgrade").start(() -> {
      try {
        com.example.jtorrent.share.PunchRetry.run(
            () -> running.get() && pieceManager != null && !pieceManager.isComplete() && !senderIsDirect(),
            () -> {
              java.util.Optional<InetSocketAddress> direct = paths.punchDirect();
              direct.ifPresent(this::downloadFromPeer);
              return direct.isPresent();
            }, paths.backoff(), Thread::sleep);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        upgrading.set(false);
      }
    });
  }

  private boolean senderIsDirect() {
    for (ActivePeer peer : getActivePeersSnapshot()) {
      if (isLinkSender(peer.getAddress()) && peer.isConnected() && peer.getConnection() != null
          && peer.getConnection().pathKind() != com.example.jtorrent.net.PathKind.RELAY) {
        return true;
      }
    }
    return false;
  }

  private void publishPathChanged(InetSocketAddress address, com.example.jtorrent.net.PathKind kind) {
    if (torrentFile != null) {
      com.example.jtorrent.events.EventBus.getInstance().publish(
          new com.example.jtorrent.events.PeerPathEvent(torrentFile.infoHash(), address, kind));
    }
  }

  private void publishPeerConnected(InetSocketAddress address, PeerConnection connection) {
    if (torrentFile == null) {
      return;
    }
    byte[] remoteId = connection.remotePeerId();
    com.example.jtorrent.events.EventBus.getInstance().publish(
        new com.example.jtorrent.events.PeerConnectedEvent(torrentFile.infoHash(), address,
            remoteId == null ? "" : bytesToHex(remoteId)));
  }

  private void announcePiece(int pieceIndex, boolean hashValid) {
    if (torrentFile == null) {
      return;
    }
    if (hashValid) {
      com.example.jtorrent.perf.Timeline.shared().mark("piece", Integer.toString(pieceIndex),
          pieceManager.getPieceLength(pieceIndex));
    }
    com.example.jtorrent.events.EventBus.getInstance().publishAsync(
        new com.example.jtorrent.events.PieceCompletedEvent(
            torrentFile.infoHash(), pieceIndex, pieceManager.getPieceLength(pieceIndex), hashValid));
  }

  /**
   * How outgoing peer connections are created (tests substitute one that records how it was called).
   *
   * @param factory creates a connection from the info hash and our peer id
   */
  public void setPeerConnectionFactory(java.util.function.BiFunction<byte[], byte[], PeerConnection> factory) {
    this.peerConnectionFactory = factory;
  }

  /**
   * Whether a torrent without trackers (or a magnet link) may be announced to a built-in list of public trackers.
   * On by default; a share is found through its link, the DHT and the relay, so it turns this off: it must not tell
   * public servers what is being shared.
   *
   * @param enabled false to use only the trackers the torrent itself names
   */
  /**
   * A peer on the local network announced this torrent (BEP 14).
   *
   * @param peer its address
   */
  public void addLocalPeer(InetSocketAddress peer) {
    if (peer.getPort() < 1 || isBanned(peer) || localPeers.size() >= MAX_LOCAL_PEERS) {
      return;
    }
    if (localPeers.add(peer)) {
      logger.info("Found a peer on the local network: %s", peer);
      localPeersArrived.set(true);
      synchronized (localPeers) {
        localPeers.notifyAll();
      }
    }
  }

  /** Wait up to the given time for a peer on the local network to turn up (returns at once if one did). */
  private void awaitLocalPeer(long millis) throws InterruptedException {
    synchronized (localPeers) {
      if (!localPeersArrived.get()) {
        localPeers.wait(millis);
      }
    }
  }

  /**
   * The peers found on the local network.
   *
   * @return their addresses
   */
  public java.util.Set<InetSocketAddress> getLocalPeers() {
    return java.util.Set.copyOf(localPeers);
  }

  /**
   * The order peers are dialled in: the link's own candidates first, then peers on the local network, then the rest.
   *
   * @param candidates the addresses from the link
   * @param local the peers found on the local network
   * @param discovered the peers from trackers, the DHT and peer exchange
   * @return all of them, each once, in that order
   */
  static java.util.Set<InetSocketAddress> dialOrder(java.util.Collection<InetSocketAddress> candidates,
      java.util.Collection<InetSocketAddress> local, java.util.Collection<InetSocketAddress> discovered) {
    java.util.Set<InetSocketAddress> order = new LinkedHashSet<>(candidates);
    order.addAll(local);
    order.addAll(discovered);
    return order;
  }

  /** Announce this torrent in the DHT so recipients (and other recipients) find this computer there. */
  private void announceToDht() {
    DhtNode node = dhtNode;
    if (node == null || !running.get() || !config.isDhtEnabled() || torrentFile == null || privateDiscovery()) {
      return;
    }
    try {
      node.announcePeer(torrentFile.infoHash(), config.getPort() > 0 ? config.getPort() : 6881);
      logger.debug("Announced %s in the DHT", torrentFile.name());
    } catch (RuntimeException e) {
      logger.warn("DHT announce failed: %s", e.getMessage());
    }
  }

  /**
   * The NodeId of the sender named in the link this download came from: its addresses are reached over the Noise
   * channel, which proves the other side is that node.
   *
   * @param nodeId the sender's NodeId, or null for a download that did not come from a link
   */
  public void setLinkSender(byte[] nodeId) {
    this.linkSender = nodeId == null ? null : nodeId.clone();
  }

  /**
   * Let the sender be reached through a relay and by a punched direct connection as well as at the link's addresses:
   * every path is tried at once and the first to finish its Noise handshake carries the transfer.
   *
   * @param paths the paths to the sender; needs {@link #setLinkSender} first
   */
  public void setSenderPaths(com.example.jtorrent.share.SenderPaths paths) {
    this.senderPaths = paths;
    if (paths != null) {
      List<InetSocketAddress> all = new ArrayList<>(initialPeers);
      all.add(paths.relayAddress());
      this.initialPeers = List.copyOf(all);
    }
  }

  /**
   * Where this node's identity comes from (the manager's); without one it is read from the state directory.
   *
   * @param source gives the identity
   */
  public void useIdentitySource(java.util.function.Supplier<com.example.jtorrent.identity.NodeIdentity> source) {
    this.identitySource = source;
  }

  /**
   * Where the UDP port shared by uTP and the DHT comes from (the manager's); without one the session binds its own
   * next to its own listener.
   *
   * @param source gives the port, or null while there is none
   */
  public void useUdpPortSource(java.util.function.Supplier<com.example.jtorrent.utp.UdpPort> source) {
    this.udpPortSource = source;
  }

  /**
   * The UDP port uTP, the DHT and hole punching share, once the session has opened it.
   *
   * @return the port, or null while it is not open
   */
  public com.example.jtorrent.utp.UdpPort sharedUdpPort() {
    return udpPort();
  }

  private com.example.jtorrent.utp.UdpPort udpPort() {
    java.util.function.Supplier<com.example.jtorrent.utp.UdpPort> source = udpPortSource;
    return source != null ? source.get() : ownUdpPort;
  }

  /** The transports to dial peers over, in order, as the {@code transport} setting says. */
  private List<java.util.function.Supplier<java.net.Socket>> transports() {
    String mode = config.getTransport();
    List<java.util.function.Supplier<java.net.Socket>> list = new ArrayList<>();
    if (!"utp".equals(mode)) {
      list.add(java.net.Socket::new);
    }
    com.example.jtorrent.utp.UdpPort port = "tcp".equals(mode) ? null : udpPort();
    if (port != null) {
      list.add(port.utp()::newSocket);
    }
    com.example.jtorrent.share.SenderPaths paths = senderPaths;
    if (paths != null) {
      list.add(new com.example.jtorrent.net.RelayTransport(paths.opener()));
    }
    return list;
  }

  /**
   * How many connections ran over uTP.
   *
   * @return the count since the session started
   */
  public int utpConnectionCount() {
    return utpConnections.get();
  }

  /**
   * How many connections ran over the Noise channel.
   *
   * @return the count since the session started
   */
  public int noiseConnectionCount() {
    return noiseConnections.get();
  }

  private com.example.jtorrent.identity.NodeIdentity identity() {
    java.util.function.Supplier<com.example.jtorrent.identity.NodeIdentity> source = identitySource;
    if (source != null) {
      return source.get();
    }
    synchronized (this) {
      if (ownIdentity == null) {
        try {
          ownIdentity = new com.example.jtorrent.identity.IdentityStore(
              java.nio.file.Path.of(config.getStateDirectory())).loadOrCreate();
        } catch (IOException e) {
          logger.error("The node identity could not be read: %s", e.getMessage());
          return null;
        }
      }
      return ownIdentity;
    }
  }

  /** Whether this address is the link's sender, which is always reached over Noise. */
  private boolean isLinkSender(InetSocketAddress peer) {
    com.example.jtorrent.share.SenderPaths paths = senderPaths;
    return linkSender != null && (initialPeers.contains(peer) || paths != null && paths.isSenderAddress(peer));
  }

  public void setInitialPeers(java.util.Collection<InetSocketAddress> peers) {
    this.initialPeers = List.copyOf(peers);
  }

  /**
   * Make the session wait, once the torrent is known and before any file is touched, until
   * {@link #confirmFileSelection()}: the time to look at the file list and choose which files to get.
   *
   * @param hold true to wait
   */
  public void holdForFileSelection(boolean hold) {
    this.holdForSelection = hold;
  }

  /**
   * Whether the session is waiting for the choice of files.
   *
   * @return true while it waits
   */
  public boolean isAwaitingFileSelection() {
    return awaitingSelection;
  }

  /** The choice of files is made: carry on. */
  public void confirmFileSelection() {
    selectionConfirmed.complete(null);
  }

  /**
   * The addresses a share link named for the sender.
   *
   * @return the addresses, empty when the session was not started from a link
   */
  public List<InetSocketAddress> getInitialPeers() {
    return initialPeers;
  }

  /**
   * Whether the built-in list of public trackers may be used.
   *
   * @return false for a share
   */
  public boolean isFallbackTrackersEnabled() {
    return fallbackTrackers;
  }

  /**
   * Try the metadata fetch again when it fails (a sender that is not reachable yet, or dropped the connection).
   *
   * @param retries how many more attempts after the first
   * @param delayMillis wait between attempts
   */
  public void setMetadataRetries(int retries, long delayMillis) {
    this.metadataRetries = retries;
    this.metadataRetryDelayMillis = delayMillis;
  }

  /**
   * How the existing folders of the output directory are listed (replaced in tests).
   *
   * @param lister the lister
   */
  public void setFolderLister(com.example.jtorrent.storage.RootFolder.Lister lister) {
    this.folderLister = lister;
  }

  /**
   * Make a connection the one the scheduler feeds for its address (a newer connection replaces an older one).
   *
   * @param address the peer address
   * @param peer the connection's entry
   */
  void registerActivePeer(InetSocketAddress address, ActivePeer peer) {
    activePeers.put(address, peer);
  }

  /**
   * A connection has ended: remove its own entry (never a newer connection's from the same address) and give back
   * the blocks that were asked of it.
   *
   * @param address the peer address
   * @param own the entry this connection registered, null if it never got that far
   * @return true if the entry was still this connection's, false if a newer connection had replaced it
   */
  boolean releaseActivePeer(InetSocketAddress address, ActivePeer own) {
    boolean stillOurs = own != null && activePeers.remove(address, own);
    BlockRequestTracker tracker = requestTracker;
    if (tracker != null) {
      tracker.cancelPeerRequests(address);
    }
    return stillOurs;
  }

  ActivePeer activePeerAt(InetSocketAddress address) {
    return activePeers.get(address);
  }

  void setRequestTracker(com.example.jtorrent.storage.BlockRequestTracker tracker) {
    this.requestTracker = tracker;
  }

  public void setDiskSpace(com.example.jtorrent.storage.DiskSpace space) {
    this.diskSpace = space;
  }

  public void setFallbackTrackersEnabled(boolean enabled) {
    this.fallbackTrackers = enabled;
  }

  private volatile boolean privateShare;
  private volatile byte[] shareKey;

  /**
   * The key of a private share being received, so its files can be read (streamed) before the download ends.
   *
   * @param key the 32-byte key from the link, or null
   */
  public void setShareKey(byte[] key) {
    this.shareKey = key == null ? null : key.clone();
  }

  /**
   * The key of a private share being received.
   *
   * @return a copy of the key, or null when this is not a private share that was received
   */
  public byte[] shareKey() {
    byte[] key = shareKey;
    return key == null ? null : key.clone();
  }

  /**
   * Mark this session as one end of a private share: its info hash is kept out of the DHT, peer exchange, local
   * discovery and fallback trackers from the first moment (before the torrent file is known), and its metadata is still
   * served so the recipient can start from the link alone.
   *
   * @param privateShare true for a private share
   */
  public void setPrivateShare(boolean privateShare) {
    this.privateShare = privateShare;
  }

  /** Whether this is one end of a private share. */
  public boolean isPrivateShare() {
    return privateShare;
  }

  /** True when this torrent must not be told to the DHT, to peers by exchange, to the local network or to trackers. */
  private boolean privateDiscovery() {
    TorrentFile torrent = torrentFile;
    return privateShare || (torrent != null && torrent.isPrivate());
  }

  public void useSharedLimits(BandwidthLimiter limiter, PeerConnectionManager manager) {
    this.bandwidthLimiter = limiter;
    this.connectionManager = manager;
    this.sharedLimits = true;
  }

  /**
   * Where the files of this torrent live. A single file goes straight into the output directory. A folder goes into
   * a root folder named after the torrent, as other clients do, except for a torrent that was already downloading
   * (or whose files are already loose in the output directory) under the older layout: that one keeps its files
   * where they are, and the choice is recorded in the state so it never flips.
   */
  private Path chooseContentDir() {
    if (!torrentFile.isMultiFile()) {
      return outputDir;
    }
    Path rooted = com.example.jtorrent.storage.RootFolder.resolve(outputDir, rootFolderName(torrentFile.name()),
        folderLister);
    String recorded = downloadState.getLayout();
    boolean legacy;
    if ("legacy".equals(recorded)) {
      legacy = true;
    } else if ("rooted".equals(recorded)) {
      legacy = false;
    } else {
      legacy = downloadState.getCompletedPieceCount() > 0 || (!payloadOnDisk(rooted) && payloadOnDisk(outputDir));
    }
    downloadState.setLayout(legacy ? "legacy" : "rooted");
    return legacy ? outputDir : rooted;
  }

  /** The torrent name as one safe folder name: no separators, no characters Windows refuses, never empty or "..". */
  static String rootFolderName(String name) {
    return rootFolderName(name, com.example.jtorrent.parser.PathSanitizer.TargetOs.current());
  }

  static String rootFolderName(String name, com.example.jtorrent.parser.PathSanitizer.TargetOs os) {
    try {
      return com.example.jtorrent.parser.PathSanitizer.name(name.replace('/', '_'), os);
    } catch (com.example.jtorrent.parser.UnsafePathException e) {
      return "torrent";
    }
  }

  /** Refuse to start a download that cannot fit, before anything is written: it would fail half way otherwise. */
  private void checkDiskSpace(Path directory) throws IOException {
    long missingByState = Math.max(0, torrentFile.totalLength() - downloadState.getDownloadedBytes());
    long missingOnDisk = 0;
    for (com.example.jtorrent.parser.FileEntry entry : torrentFile.files()) {
      Path file = directory.resolve(entry.path());
      long present = Files.isRegularFile(file) ? Files.size(file) : 0;
      missingOnDisk += Math.max(0, entry.length() - present);
    }
    long needed = Math.min(missingByState, missingOnDisk);
    long free = diskSpace.usableBytes(directory);
    if (needed > free) {
      throw new com.example.jtorrent.storage.InsufficientDiskSpaceException(String.format(java.util.Locale.ROOT,
          "Not enough free space in %s: this download still needs %,d bytes and %,d bytes are free", directory, needed,
          free));
    }
  }

  /** Whether any file of the torrent is already in the output directory (before the disk manager creates them). */
  private boolean payloadOnDisk(Path base) {
    for (com.example.jtorrent.parser.FileEntry entry : torrentFile.files()) {
      Path file = base.resolve(entry.path());
      try {
        if (Files.isRegularFile(file) && Files.size(file) > 0) {
          return true;
        }
      } catch (IOException e) {
        logger.debug("Cannot look at %s: %s", file, e.getMessage());
      }
    }
    return false;
  }

  /**
   * A torrent with no saved state whose files are already there (content that was just made into a torrent, or
   * downloaded earlier by another program): check every piece and keep the ones that verify, so the torrent starts
   * as a seed or only fetches what is missing.
   */
  private void adoptExistingPayload() {
    try {
      int valid = pieceVerifier.recheckAllPieces();
      long bytes = 0;
      for (int i = 0; i < pieceManager.getPieceCount(); i++) {
        if (pieceManager.getPieceState(i) == PieceState.COMPLETE) {
          downloadState.markPieceComplete(i);
          bytes += pieceManager.getPieceLength(i);
        }
      }
      downloadState.setDownloadedBytes(bytes);
      logger.info("Found %d of %d pieces already on disk", valid, pieceManager.getPieceCount());
    } catch (IOException e) {
      logger.warn("Could not check the files that are already there: %s", e.getMessage());
    }
  }

  private void initializeComponents() throws IOException {
    logger.debug("Initializing components");

    // Piece manager
    pieceManager = new PieceManager(
        torrentFile.pieces().size(),
        torrentFile.pieceLength(),
        torrentFile.totalLength());
    if (downloadState != null) {
      restoreFilePriorities();
    }

    // Restore completed pieces from state
    if (downloadState != null) {
      logger.warn("***** INIT: Restoring download state *****");
      logger.warn("INIT: Downloaded %d bytes, %d/%d pieces complete",
          downloadState.getDownloadedBytes(), downloadState.getCompletedPieceCount(), downloadState.getPieceCount());

      for (int i = 0; i < downloadState.getPieceCount(); i++) {
        if (downloadState.isPieceComplete(i)) {
          pieceManager.setPieceState(i, PieceState.COMPLETE);
        }
      }
      logger.warn("INIT: Restored %d completed pieces", downloadState.getCompletedPieceCount());

      // CRITICAL FIX: Reset DOWNLOADING pieces to MISSING
      // Since DownloadState doesn't track blocks, DOWNLOADING pieces have no block
      // data
      int resetCount = 0;
      logger.warn("***** INIT: Scanning for DOWNLOADING pieces *****");
      for (int i = 0; i < pieceManager.getPieceCount(); i++) {
        PieceState state = pieceManager.getPieceState(i);
        if (state == PieceState.DOWNLOADING) {
          pieceManager.setPieceState(i, PieceState.MISSING);
          resetCount++;
        }
      }
      if (resetCount > 0) {
        logger.warn("***** INIT: Reset %d DOWNLOADING pieces to MISSING *****", resetCount);
      } else {
        logger.warn("***** INIT: No DOWNLOADING pieces found *****");
      }
      logger.warn("INIT: Final state - completed=%d downloading=%d missing=%d",
          pieceManager.getCompletedCount(), pieceManager.getDownloadingCount(),
          pieceManager.getPieceCount() - pieceManager.getCompletedCount() - pieceManager.getDownloadingCount());
    }

    // Disk manager
    diskManager = new DiskManager(
        contentDir,
        torrentFile.files(),
        torrentFile.pieceLength(),
        torrentFile.pieces().size(),
        torrentFile.totalLength());
    diskManager.preallocate(file -> getFilePriority(torrentFile.files().indexOf(file))
        != com.example.jtorrent.storage.FilePriority.SKIP);

    // Piece verifier (concatenate piece hashes into single byte array)
    List<byte[]> piecesList = torrentFile.pieces();
    byte[] piecesConcat = new byte[piecesList.size() * 20];
    for (int i = 0; i < piecesList.size(); i++) {
      System.arraycopy(piecesList.get(i), 0, piecesConcat, i * 20, 20);
    }
    pieceVerifier = new PieceVerifier(
        diskManager,
        pieceManager,
        piecesConcat);

    // Blocks are written, and finished pieces hashed, off the threads that read from the network
    blockWriter = new BlockWriter(diskManager::writeBlock, WRITE_BEHIND_BYTES);
    hashPool = Executors.newFixedThreadPool(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)),
        runnable -> {
          Thread hasher = new Thread(runnable, "piece-hasher");
          hasher.setDaemon(true);
          return hasher;
        });

    // Choker
    choker = new Choker(config.getUploadSlots(), logger);

    // Bandwidth limiter
    if (bandwidthLimiter == null) {
      bandwidthLimiter = new BandwidthLimiter(
          config.getMaxUploadBytesPerSec(),
          config.getMaxDownloadBytesPerSec());
    }

    // Peer connection manager (shared across torrents when the application provides one)
    if (connectionManager == null) {
      connectionManager = new PeerConnectionManager(new PeerScoring(config.getMaxCorruptPieces(),
          address -> banPeer(address.getHostAddress())));
      connectionManager.setMaxGlobalPeers(config.getMaxGlobalPeers());
    }
    connectionManager.setMaxPeersPerTorrent(bytesToHex(torrentFile.infoHash()), config.getMaxPeers());

    // Block request tracker for pipelining
    requestTracker = new BlockRequestTracker(() -> config.getPieceTimeout());
    // the queue of each peer is what limits requests (RequestScheduler); the tracker only guards against runaway
    requestTracker.setLimits(1024, 16384);
    PeerWindows windows = new PeerWindows(config::getRequestQueueSize, System::nanoTime, config::getPieceTimeout);
    peerWindows = windows;
    requestTracker.setPeerTimeout(windows::timeoutMillisFor);

    // Transfer statistics aggregator
    transferStats = new TransferStats(logger, "Download");
    if (downloadState != null) {
      transferStats.restoreFrom(downloadState);
    }

    // Request scheduler for pipeline management
    requestScheduler = new RequestScheduler(requestTracker, pieceManager, transferStats, logger,
        config::getRequestQueueSize, windows, System::currentTimeMillis);
    requestScheduler.setPendingWrites(blockWriter::isPending);

    // Upload handler for sending pieces
    uploadHandler = new UploadHandler(diskManager, pieceManager, transferStats, logger);

    // Start choking algorithm thread
    startChokingThread();

    // Start incoming peer listener for uploads
    startIncomingPeerListener();

    // Start request scheduler thread
    startSchedulerThread();

    // DHT node
    if (config.isDhtEnabled()) {
      try {
        dhtNode = new DhtNode(dhtSettings());
        dhtGeneration.incrementAndGet();
      } catch (Exception e) {
        logger.warn("Failed to start DHT node: %s", e.getMessage());
      }
    }

    // TUI
    tui = new DownloadTui();

    logger.debug("Components initialized");
  }

  /**
   * Start request scheduler thread for pipelined block requests.
   */
  private void startSchedulerThread() {
    schedulerThread = new Thread(() -> {
      while (running.get() && !pieceManager.isComplete()) {
        try {
          // Get list of active peers
          List<ActivePeer> activePeerList = getActivePeerList();

          // Run scheduler tick to fill pipeline
          requestScheduler.tick(activePeerList);

          // Update pieces in progress for stats
          transferStats.setPiecesInProgress(pieceManager.getDownloadingCount());

          // Log aggregated stats every 10 seconds
          transferStats.logIfDue(10000, requestTracker.getTotalRequestCount());

          // Perform peer eviction if we have too many peers
          evictSlowPeersIfNeeded();

          // Sleep for scheduler interval
          Thread.sleep(50); // 50ms scheduler tick: one tick refills at most 15 requests per peer, so this bounds throughput

        } catch (InterruptedException e) {
          break;
        } catch (Exception e) {
          logger.error("Error in scheduler thread", e);
        }
      }
    }, "Request-Scheduler");
    schedulerThread.setDaemon(true);
    schedulerThread.start();
    logger.info("Started request scheduler thread (pipeline: up to 50 requests, 250ms tick)");
  }

  /**
   * Get list of active peers eligible for block requests.
   * Active peers are:
   * - Handshake complete
   * - Not choking us
   * - Have pieces we need
   * - Below request capacity
   * 
   * @return List of active peers
   */
  private List<ActivePeer> getActivePeerList() {
    List<ActivePeer> result = new ArrayList<>();

    if (activePeers == null) {
      return result;
    }

    for (ActivePeer peer : activePeers.values()) {
      if (peer == null) {
        continue;
      }

      // Check if peer is unchoked
      if (peer.isPeerChoking()) {
        continue;
      }

      // Check if peer has bitfield
      if (peer.getBitfield() == null) {
        continue;
      }

      // Check if peer has pieces we need
      if (!pieceManager.needsAnyOf(peer.getBitfield())) {
        continue;
      }

      // how many requests the peer may have is the scheduler's decision (the window of each peer)
      result.add(peer);
    }

    return result;
  }

  /**
   * Evict slow peers if we exceed MAX_PEERS_GLOBAL.
   */
  private void evictSlowPeersIfNeeded() {
    if (activePeers.size() <= MAX_PEERS_GLOBAL) {
      return;
    }

    // Sort peers by download rate (ascending)
    List<ActivePeer> sortedPeers = activePeers.values().stream()
        .sorted(Comparator.comparingDouble(ActivePeer::getDownloadRate))
        .collect(Collectors.toList());

    // Remove slowest peers
    int toRemove = activePeers.size() - MAX_PEERS_GLOBAL;
    for (int i = 0; i < toRemove && i < sortedPeers.size(); i++) {
      ActivePeer peer = sortedPeers.get(i);
      logger.info("Evicting slow peer %s (rate: %.1f KB/s)",
          peer.getAddress(), peer.getDownloadRate() / 1024.0);

      // Cancel pending requests
      requestTracker.cancelPeerRequests(peer.getAddress());

      // Remove from active peers
      activePeers.remove(peer.getAddress());

      // Close connection
      try {
        peer.getConnection().close();
      } catch (Exception e) {
        logger.debug("Error closing evicted peer: %s", e.getMessage());
      }
    }
  }

  /**
   * Discover peers from trackers and DHT.
   */
  private Set<InetSocketAddress> discoverPeers() {
    return discoverPeers(batch -> {
    });
  }

  /** How long one discovery round waits for its slowest source before it reports what it has. */
  private static final long DISCOVERY_WAIT_MS = 20_000;
  /** How long a DHT lookup waits for the first node to answer before it tries with what it knows. */
  private static final long DHT_CONTACT_WAIT_MS = 5_000;

  /**
   * Ask every tracker and the DHT at the same time. {@code onPeers} gets the peers of each source the moment it
   * answers (the link's own addresses and local peers first), so connecting starts with the first answer.
   *
   * @param onPeers receives each batch of new candidate addresses, banned ones removed
   * @return every address found, in dial order
   */
  private Set<InetSocketAddress> discoverPeers(java.util.function.Consumer<java.util.Collection<InetSocketAddress>> onPeers) {
    logger.info("Starting peer discovery (trackers + DHT, all at once)...");

    boolean isPrivateTorrent = privateDiscovery();
    if (isPrivateTorrent) {
      logger.info("Private torrent detected - DHT and PEX disabled");
    }

    List<String> trackersToQuery = trackerUrls();
    if (trackersToQuery.size() > 0 && torrentFile.primaryAnnounce() == null
        && torrentFile.announceList().isEmpty()) {
      logger.warn("No trackers in torrent file, using fallback public trackers");
    }

    List<PeerDiscovery.Source> sources = new ArrayList<>();
    for (String trackerUrl : trackersToQuery) {
      sources.add(new PeerDiscovery.Source() {
        @Override
        public String name() {
          return trackerUrl;
        }

        @Override
        public java.util.Collection<InetSocketAddress> find() throws Exception {
          List<InetSocketAddress> found = new ArrayList<>();
          for (PeerEndpoint peer : queryTracker(trackerUrl)) {
            found.add(peer.address());
          }
          return found;
        }
      });
    }
    DhtNode node = dhtNode;
    if (!isPrivateTorrent && config.isDhtEnabled() && node != null) {
      sources.add(new PeerDiscovery.Source() {
        @Override
        public String name() {
          return "dht";
        }

        @Override
        public java.util.Collection<InetSocketAddress> find() {
          return find(found -> {
          });
        }

        @Override
        public java.util.Collection<InetSocketAddress> find(
            java.util.function.Consumer<java.util.Collection<InetSocketAddress>> early) {
          node.awaitFirstContact(DHT_CONTACT_WAIT_MS);
          return node.getPeers(torrentFile.infoHash(), early);
        }
      });
    } else if (isPrivateTorrent) {
      logger.debug("Skipping DHT for private torrent");
    } else {
      logger.info("DHT disabled or not initialized");
    }

    // what the link and the local network named needs no asking
    Set<InetSocketAddress> known = withoutBanned(dialOrder(initialPeers, localPeers, metadataPeers));
    if (!known.isEmpty()) {
      onPeers.accept(known);
    }

    PeerDiscovery.Observer observer = new PeerDiscovery.Observer() {
      @Override
      public void asked(String source) {
        logger.info("Asking %s", source);
        com.example.jtorrent.perf.Timeline.shared().mark(source.equals("dht") ? "dht-ask" : "tracker-ask", source, 0);
      }

      @Override
      public void answered(String source, int count) {
        logger.info("%s returned %d peer(s)", source, count);
        com.example.jtorrent.perf.Timeline.shared().mark(source.equals("dht") ? "dht-reply" : "tracker-reply", source,
            count);
      }

      @Override
      public void streamed(String source, int count) {
        com.example.jtorrent.perf.Timeline.shared().mark(source.equals("dht") ? "dht-first" : "tracker-first", source,
            count);
      }

      @Override
      public void failed(String source, Exception reason) {
        logger.warn("Asking %s failed: %s", source, reason.getMessage());
        if (!source.equals("dht")) {
          com.example.jtorrent.perf.Timeline.shared().mark("tracker-fail", source, 0);
        }
      }
    };
    Set<InetSocketAddress> found = PeerDiscovery.run(sources,
        batch -> onPeers.accept(withoutBanned(new LinkedHashSet<>(batch))), observer, DISCOVERY_WAIT_MS);

    Set<InetSocketAddress> allowed = withoutBanned(dialOrder(initialPeers, localPeers, found));
    logger.info("Peer discovery complete: found %d total peer(s), %d after removing banned addresses (%d from the link)",
        found.size(), allowed.size(), initialPeers.size());
    return allowed;
  }

  private final java.util.concurrent.atomic.AtomicBoolean discovering = new java.util.concurrent.atomic.AtomicBoolean();
  private final java.util.concurrent.atomic.AtomicBoolean firstDiscoveryDone = new java.util.concurrent.atomic.AtomicBoolean();
  private final java.util.concurrent.atomic.AtomicBoolean peersEverFound = new java.util.concurrent.atomic.AtomicBoolean();
  private final java.util.concurrent.atomic.AtomicInteger activeWorkers = new java.util.concurrent.atomic.AtomicInteger();

  /** Run one discovery round in the background (never two at once); peers go to {@code onPeers} as they come. */
  private void startDiscoveryRound(java.util.function.Consumer<java.util.Collection<InetSocketAddress>> onPeers) {
    if (!discovering.compareAndSet(false, true)) {
      return;
    }
    Thread.ofVirtual().name("peer-discovery").start(() -> {
      try {
        discoverPeers(onPeers);
      } catch (RuntimeException e) {
        logger.warn("Peer discovery failed: %s", e.getMessage());
      } finally {
        firstDiscoveryDone.set(true);
        discovering.set(false);
      }
    });
  }

  /** Candidate addresses kept for later dialling (turned away at a limit, or found while all workers were busy). */
  private static final int MAX_CANDIDATES = 2000;

  /** Addresses that did not answer lately: they are left alone for a while instead of being dialled every round. */
  private final FailedPeers failedPeers = new FailedPeers();

  /** Give an address a worker if one is free, else keep it as a candidate. Returns true if it was new. */
  private boolean takePeer(InetSocketAddress peer, Set<InetSocketAddress> peers, ExecutorService executor,
      List<Future<?>> workers) {
    if (failedPeers.waiting(peer, clock.getAsLong())) {
      return false;
    }
    synchronized (peers) {
      if (!peers.add(peer)) {
        return false;
      }
    }
    peersEverFound.set(true);
    if (activeWorkers.get() < MAX_CONCURRENT_WORKERS) {
      submitWorker(executor, workers, peer);
    } else if (deferredPeers.size() < MAX_CANDIDATES) {
      deferPeer(peer);
    }
    return true;
  }

  private void submitWorker(ExecutorService executor, List<Future<?>> workers, InetSocketAddress peer) {
    activeWorkers.incrementAndGet();
    try {
      workers.add(executor.submit(() -> {
        try {
          downloadFromPeer(peer);
        } finally {
          activeWorkers.decrementAndGet();
        }
      }));
    } catch (java.util.concurrent.RejectedExecutionException e) {
      activeWorkers.decrementAndGet(); // the session is stopping
    }
  }

  /**
   * Get fallback public trackers when torrent has no trackers.
   *
   * @return list of fallback tracker URLs
   */
  private List<String> getFallbackTrackers() {
    return Arrays.asList(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.tracker.cl:1337/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://tracker.moeking.me:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker1.bt.moack.co.kr:80/announce",
        "udp://tracker.tiny-vps.com:6969/announce",
        "udp://open.stealth.si:80/announce");
  }

  /**
   * Query a tracker for peers (for regular torrents with TorrentFile). The announcer decides
   * whether an announce is due and which BEP 3 event it carries.
   */
  private List<PeerEndpoint> queryTracker(String announceUrl) throws Exception {
    return queryTracker(announceUrl, false);
  }

  private List<PeerEndpoint> queryTracker(String announceUrl, boolean force) throws Exception {
    if (torrentFile == null) {
      throw new IllegalStateException("TorrentFile is null - use queryTracker with an info hash");
    }
    return queryTracker(announceUrl, torrentFile.infoHash(), force);
  }

  /**
   * Query a tracker for peers (for magnet links or when TorrentFile not yet available).
   *
   * @param announceUrl tracker announce URL
   * @param infoHash    torrent info hash
   * @param force       announce even if the tracker's interval has not elapsed
   * @return list of peer endpoints (empty when no announce was due)
   * @throws Exception if tracker query fails
   */
  private List<PeerEndpoint> queryTracker(String announceUrl, byte[] infoHash, boolean force)
      throws Exception {
    TrackerAnnouncer.Result result = announcerFor(infoHash)
        .announce(announceUrl, getConnectedPeerCount() == 0, force);
    if (!result.announced()) {
      logger.debug("Announce to %s not due yet", announceUrl);
      return new ArrayList<>();
    }
    totalSeeders.set(result.seeders());
    totalLeechers.set(result.leechers());
    logger.info("Tracker reports: %d seeders, %d leechers", result.seeders(), result.leechers());
    return new ArrayList<>(result.peers());
  }

  /**
   * What is known about each tracker of this torrent: contacted or not, the last answer and any error.
   *
   * @return one entry per tracker
   */
  public List<TrackerStatus> getTrackerStatuses() {
    List<String> urls = trackerUrls();
    TrackerAnnouncer announcer;
    synchronized (this) {
      announcer = trackerAnnouncer;
    }
    if (announcer == null) {
      List<TrackerStatus> statuses = new ArrayList<>();
      urls.forEach(url -> statuses.add(TrackerStatus.notContacted(url)));
      return statuses;
    }
    return announcer.statuses(urls);
  }

  private synchronized TrackerAnnouncer announcerFor(byte[] infoHash) {
    if (trackerAnnouncer == null) {
      trackerAnnouncer = new TrackerAnnouncer(infoHash, getPeerId(), config::getPort,
          this::announceTotals, System::currentTimeMillis, TrackerAnnouncer.defaultTransport());
    }
    return trackerAnnouncer;
  }

  /** Real figures for tracker announces; during magnet metadata exchange nothing is known yet. */
  private TrackerAnnouncer.Totals announceTotals() {
    long uploaded = getTotalUploadedBytes();
    if (torrentFile == null || downloadState == null) {
      return new TrackerAnnouncer.Totals(uploaded, 0, 0);
    }
    long downloaded = downloadState.getDownloadedBytes();
    return new TrackerAnnouncer.Totals(uploaded, downloaded,
        Math.max(0, torrentFile.totalLength() - downloaded));
  }

  /** Trackers of this torrent (primary, announce-list and, for public torrents, fallbacks). */
  private List<String> trackerUrls() {
    List<String> urls = new ArrayList<>();
    if (torrentFile == null) {
      return urls;
    }
    if (torrentFile.primaryAnnounce() != null) {
      urls.add(torrentFile.primaryAnnounce().toString());
    }
    for (URI tracker : torrentFile.announceList()) {
      if (!urls.contains(tracker.toString())) {
        urls.add(tracker.toString());
      }
    }
    if (urls.isEmpty() && !privateDiscovery() && fallbackTrackers) {
      urls.addAll(getFallbackTrackers());
    }
    return urls;
  }

  /** Tell the trackers the download finished, once, if it finished during this session. */
  private void announceCompletedOnce() {
    if (trackerAnnouncer != null && completedAnnounced.compareAndSet(false, true)) {
      trackerAnnouncer.announceCompleted(trackerUrls());
    }
  }

  /** Best-effort STOPPED announce on shutdown, bounded so a dead tracker cannot stall stop(). */
  private void announceStopped() {
    TrackerAnnouncer announcer = trackerAnnouncer;
    if (announcer == null) {
      return;
    }
    ExecutorService stopper = Executors.newSingleThreadExecutor();
    Future<?> task = stopper.submit(() -> announcer.announceStopped(trackerUrls()));
    try {
      task.get(STOP_ANNOUNCE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (Exception e) {
      task.cancel(true);
      logger.warn("Stopped announce did not finish: %s", e.getMessage());
    } finally {
      stopper.shutdownNow();
    }
  }

  /**
   * The peer ID this session presents to trackers, peers and metadata fetches.
   *
   * @return 20-byte peer ID
   */
  public byte[] getPeerId() {
    return peerId.clone();
  }

  /**
   * Start periodic state saver.
   */
  private void startStateSaver() {
    stateSaverThread = new Thread(() -> {
      while (running.get()) {
        try {
          Thread.sleep(STATE_SAVE_INTERVAL_MS);
          if (downloadState != null) {
            Path stateFile = Paths.get(config.getStateDirectory(),
                downloadState.getStateFileName());
            syncUploadedBytes();
          downloadState.save(stateFile);
            logger.debug("Saved download state");
          }
        } catch (InterruptedException e) {
          break;
        } catch (IOException e) {
          logger.error("Failed to save state", e);
        }
      }
    }, "State-Saver");
    stateSaverThread.setDaemon(true);
    stateSaverThread.start();
  }

  /**
   * Start choking algorithm thread for upload management.
   */
  private void startChokingThread() {
    cancelChokeTimer = chokeTimer.schedule(CHOKE_ROUND_MILLIS, this::runChokeRound);
    cancelKeepAliveTimer = chokeTimer.schedule(KEEP_ALIVE_ROUND_MILLIS, this::runKeepAliveRound);
    if (pexAllowed()) {
      cancelPexTimer = chokeTimer.schedule(PEX_ROUND_MILLIS, this::runPexRound);
    }
    logger.info("Started choking rounds (6 regular + 1 optimistic unchoke)");
  }

  /**
   * A peer that has just said it is interested gets a free upload slot at once instead of at the next ten-second
   * round: someone who opened a share link would otherwise wait up to ten seconds for the first byte. Peers beyond the
   * slots still wait for the round, which stays in charge of who keeps a slot.
   */
  private void unchokeAtOnceIfSlotFree(String peerId, PeerConnection connection) {
    if (!running.get() || currentlyUnchokedPeers.size() >= choker.getUploadSlots()
        || !currentlyUnchokedPeers.add(peerId)) {
      return;
    }
    try {
      connection.send(new Message(Message.UNCHOKE));
      transferStats.recordPeerUnchoked();
      logger.info("[UPLOAD] Unchoked %s at once (free upload slot)", peerId);
    } catch (IOException e) {
      currentlyUnchokedPeers.remove(peerId);
      logger.debug("Failed to unchoke %s: %s", peerId, e.getMessage());
    }
  }

  /** One unchoke round: tit-for-tat while downloading, by upload rate once seeding. */
  private void runChokeRound() {
    if (!running.get()) {
      return;
    }
    try {
          if (choker != null) {
            // One round of the BEP 3 algorithm: the choker decides, this method sends the messages
            choker.updateAllRates(CHOKE_ROUND_MILLIS);
            boolean seeding = pieceManager != null && pieceManager.isComplete();
            // slots follow what this computer has been seen to upload: the configured number is the least
            peakUploadRate = Math.max(peakUploadRate * 0.98, choker.getTotalUploadRate());
            choker.setUploadSlots(Choker.slotsForRate(peakUploadRate, config.getUploadSlots()));
            Set<String> newUnchokedPeers = choker.runChokingAlgorithm(seeding);
            List<PeerStats> allPeers = new ArrayList<>(choker.getAllPeerStats().values());

            // *** CRITICAL FIX: Actually send UNCHOKE/CHOKE wire protocol messages ***
            // Send UNCHOKE to newly unchoked peers
            for (String peerId : newUnchokedPeers) {
              if (!currentlyUnchokedPeers.contains(peerId)) {
                PeerConnection conn = peerIdToConnection.get(peerId);
                if (conn != null && conn.isConnected()) {
                  try {
                    conn.send(new Message(Message.UNCHOKE));
                    currentlyUnchokedPeers.add(peerId);
                    transferStats.recordPeerUnchoked();
                    logger.info("[UPLOAD] Sent UNCHOKE to peer %s", peerId);
                  } catch (IOException e) {
                    logger.debug("Failed to send UNCHOKE to %s: %s", peerId, e.getMessage());
                  }
                }
              }
            }

            // Send CHOKE to peers we're no longer unchoking
            Set<String> toChoke = new HashSet<>(currentlyUnchokedPeers);
            toChoke.removeAll(newUnchokedPeers);
            for (String peerId : toChoke) {
              PeerConnection conn = peerIdToConnection.get(peerId);
              if (conn != null && conn.isConnected()) {
                try {
                  conn.send(new Message(Message.CHOKE));
                  currentlyUnchokedPeers.remove(peerId);
                  transferStats.recordPeerChoked();
                  logger.info("[UPLOAD] Sent CHOKE to peer %s", peerId);
                } catch (IOException e) {
                  logger.debug("Failed to send CHOKE to %s: %s", peerId, e.getMessage());
                }
              } else {
                currentlyUnchokedPeers.remove(peerId);
              }
            }

            // Log choking decisions
            if (!allPeers.isEmpty()) {
              logger.info("[CHOKER] %d peers, %d unchoked (upload slots)",
                  allPeers.size(), newUnchokedPeers.size());
              logger.debug("Upload: %.1f KB/s, Download: %.1f KB/s",
                  choker.getTotalUploadRate() / 1024.0,
                  choker.getTotalDownloadRate() / 1024.0);
            }
          }
    } catch (Exception e) {
      logger.error("Error in choking round: %s", e.getMessage());
    }
  }

  /**
   * Listen for incoming peers on our own port. Sessions that belong to a {@link TorrentSessionManager} do not: the
   * manager's single listener hands them their peers through {@link #acceptInboundPeer}.
   */
  private void startIncomingPeerListener() {
    if (sharedLimits) {
      return;
    }
    int port = config.getPort() > 0 ? config.getPort() : 6881;
    try {
      ownListener = new InboundListener(port, address -> banlist().isBanned(address),
          hash -> java.util.Arrays.equals(hash, torrentFile.infoHash()) ? this : null, connectionManager,
          config::getEncryption, () -> java.util.List.of(torrentFile.infoHash()), this::identity);
    } catch (IOException e) {
      logger.error("[UPLOAD] Failed to start incoming peer listener on port %d: %s", port, e.getMessage());
    }
    if (ownListener != null && !"tcp".equals(config.getTransport())) {
      try {
        ownUdpPort = com.example.jtorrent.utp.UdpPort.bind(new InetSocketAddress(port));
        ownUdpPort.utp().onAccept(ownListener::serveAccepted);
      } catch (java.net.SocketException e) {
        logger.warn("uTP is off: UDP port %d could not be bound: %s", port, e.getMessage());
      }
    }
  }

  /**
   * Whether the session is far enough along to take over an incoming connection.
   *
   * @return true when running with its components in place
   */
  public boolean isAcceptingPeers() {
    return running.get() && pieceManager != null && uploadHandler != null && connectionManager != null
        && choker != null;
  }

  /**
   * Take over an incoming connection whose handshake the listener has read; returns when the peer has gone.
   *
   * @param socket the connection
   * @param remoteAddress the peer's address
   * @param remoteHandshake the 68 handshake bytes the peer sent
   * @param in the (decrypted) input to read the rest from
   * @param out the (encrypting) output to answer on
   * @param encrypted whether the connection is RC4 encrypted
   */
  public void acceptInboundPeer(Socket socket, InetSocketAddress remoteAddress, byte[] remoteHandshake,
      java.io.InputStream in, java.io.OutputStream out, boolean encrypted) {
    handleIncomingPeer(socket, remoteAddress, remoteHandshake, in, out, encrypted);
  }

  /**
   * Handle an incoming peer connection (for upload).
   */
  private void handleIncomingPeer(Socket clientSocket, InetSocketAddress remoteAddress, byte[] remoteHandshake,
      java.io.InputStream in, java.io.OutputStream out, boolean encrypted) {
    PeerConnection peer = null;
    String peerIdStr = remoteAddress.toString();
    String torrentId = bytesToHex(torrentFile.infoHash());
    boolean halfOpen = false;
    boolean registered = false;

    try {
      // The listener already checked the ban list and the connection limits and reserved a slot for us
      halfOpen = true;

      // Create peer connection and accept the socket
      peer = new PeerConnection(torrentFile.infoHash(), getPeerId());
      peer.setClock(clock);
      peer.setBandwidthLimiter(bandwidthLimiter, torrentId);
      peer.accept(clientSocket, in, out, encrypted, 30000); // 30 second timeout

      // Answer the handshake the listener already read
      peer.handshake(remoteHandshake);

      if (!peer.isHandshakeComplete()) {
        logger.debug("[UPLOAD] Handshake failed with incoming peer %s", remoteAddress);
        peer.close();
        return;
      }

      registered = connectionManager.registerPeer(remoteAddress, peer,
          new PeerStats(peerIdStr, remoteAddress), torrentId);
      connectionManager.endConnect(torrentId);
      halfOpen = false;
      if (!registered) {
        logger.debug("[UPLOAD] Could not register incoming peer %s (limits reached)", remoteAddress);
        peer.close();
        return;
      }

      logger.info("[UPLOAD] Handshake complete with incoming peer %s", remoteAddress);
      onPeerHandshakeComplete(remoteAddress);
      publishPeerConnected(remoteAddress, peer);
      beginExtensions(peer, null);

      // Register with choker
      PeerStats chokerStats = choker.addPeer(peerIdStr);
      peerIdToConnection.put(peerIdStr, peer);
      inboundPeers.put(remoteAddress, new ActivePeer(remoteAddress, peer, chokerStats));
      PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.PEERS_CONNECTED);

      // Send our bitfield
      java.util.BitSet ourBitfield = pieceManager.getCompleteBitfield();
      if (ourBitfield.cardinality() > 0) {
        byte[] bitfieldBytes = bitSetToBytes(ourBitfield, pieceManager.getPieceCount());
        peer.send(new Message(Message.BITFIELD, bitfieldBytes));
        logger.debug("[UPLOAD] Sent BITFIELD to incoming peer %s (%d pieces)",
            remoteAddress, ourBitfield.cardinality());
      }

      // Main loop - handle messages from the incoming peer
      final PeerConnection finalPeer = peer;
      final PeerStats finalChokerStats = chokerStats;

      while (running.get() && peer.isConnected()) {
        try {
          Message msg = peer.receive();
          if (msg == null)
            continue;

          switch (msg.type()) {
            case Message.INTERESTED:
              logger.info("[UPLOAD] Incoming peer %s is INTERESTED", remoteAddress);
              finalChokerStats.setPeerInterested(true);
              unchokeAtOnceIfSlotFree(peerIdStr, finalPeer);
              break;

            case Message.NOT_INTERESTED:
              logger.info("[UPLOAD] Incoming peer %s is NOT_INTERESTED", remoteAddress);
              finalChokerStats.setPeerInterested(false);
              break;

            case Message.REQUEST:
              byte[] reqPayload = msg.payload();
              if (reqPayload != null && reqPayload.length >= 12) {
                java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(reqPayload);
                int pieceIdx = buf.getInt();
                int offset = buf.getInt();
                int length = buf.getInt();

                logger.info("[UPLOAD-REQUEST] Incoming peer %s requested piece=%d offset=%d len=%d",
                    remoteAddress, pieceIdx, offset, length);

                transferStats.recordUploadRequest();

                // Check if we've unchoked this peer
                if (currentlyUnchokedPeers.contains(peerIdStr)) {
                  boolean sent = uploadHandler.sendPiece(finalPeer, remoteAddress, pieceIdx, offset, length,
                      null, finalChokerStats);
                  if (sent) {
                    logger.info("[UPLOAD] Sent piece=%d offset=%d len=%d to incoming peer %s",
                        pieceIdx, offset, length, remoteAddress);
                  }
                } else {
                  logger.debug("[UPLOAD] Not sending to %s - peer is CHOKED", remoteAddress);
                }
              }
              break;

            case Message.HAVE:
              // Track what pieces the peer has (they might want to swap)
              byte[] havePayload = msg.payload();
              if (havePayload.length >= 4) {
                int pieceIdx = java.nio.ByteBuffer.wrap(havePayload).getInt();
                peer.updatePeerHasPiece(pieceIdx, pieceManager.getPieceCount());
              }
              break;

            case Message.BITFIELD:
              byte[] bitfieldBytes = msg.payload();
              java.util.BitSet bitfield = bytesToBitSet(bitfieldBytes, pieceManager.getPieceCount());
              peer.setPeerBitfield(bitfield, pieceManager.getPieceCount());
              logger.debug("[UPLOAD] Received BITFIELD from incoming peer %s (%d pieces)",
                  remoteAddress, bitfield.cardinality());
              break;

            case Message.KEEP_ALIVE:
              // Ignore
              break;

            case Message.EXTENDED:
              handleExtended(finalPeer, remoteAddress, msg);
              break;

            case Message.CHOKE:
            case Message.UNCHOKE:
              // Track peer's choking state for potential reciprocal download
              break;

            default:
              logger.debug("[UPLOAD] Unhandled message type %d from %s", msg.type(), remoteAddress);
          }
        } catch (java.net.SocketTimeoutException e) {
          // Normal timeout, continue
        } catch (IOException e) {
          logger.debug("[UPLOAD] IO error with incoming peer %s: %s", remoteAddress, e.getMessage());
          break;
        }
      }

    } catch (Exception e) {
      logger.debug("[UPLOAD] Error handling incoming peer %s: %s", remoteAddress, e.getMessage());
    } finally {
      // Cleanup
      if (halfOpen) {
        connectionManager.endConnect(torrentId);
      }
      if (registered) {
        connectionManager.removePeer(remoteAddress, "incoming peer finished");
      }
      onPeerDisconnected(remoteAddress);
      inboundPeers.remove(remoteAddress);
      peerIdToConnection.remove(peerIdStr);
      currentlyUnchokedPeers.remove(peerIdStr);
      if (choker != null) {
        choker.removePeer(peerIdStr);
      }
      if (peer != null) {
        try {
          peer.close();
        } catch (Exception ignored) {
        }
      }
      logger.info("[UPLOAD] Disconnected incoming peer %s", remoteAddress);
    }
  }

  /**
   * Wait for download completion.
   */
  private void waitForCompletion() {
    logger.info("Starting download with peer workers...");

    // Peers are handed to workers as the trackers and the DHT answer; nothing waits for the slowest source.
    Set<InetSocketAddress> peers = new LinkedHashSet<>();
    ExecutorService executor = Executors.newFixedThreadPool(MAX_CONCURRENT_WORKERS);
    List<Future<?>> workers = new java.util.concurrent.CopyOnWriteArrayList<>();
    java.util.function.Consumer<java.util.Collection<InetSocketAddress>> take = batch -> {
      int fresh = 0;
      for (InetSocketAddress candidate : batch) {
        if (takePeer(candidate, peers, executor, workers)) {
          fresh++;
        }
      }
      if (fresh > 0) {
        logger.info("%d new candidate peer(s) (workers: %d/%d, waiting: %d)", fresh, activeWorkers.get(),
            MAX_CONCURRENT_WORKERS, deferredPeers.size());
      }
    };
    startDiscoveryRound(take); // also when complete: the tracker is told this is a seed
    // dial the candidates that were turned away at a limit as soon as a slot frees, not once a second
    Thread dialer = Thread.ofVirtual().name("peer-dialer").start(() -> {
      while (running.get() && !Thread.currentThread().isInterrupted()) {
        try {
          startDeferredPeers(executor, workers);
          Thread.sleep(200);
        } catch (InterruptedException e) {
          return;
        }
      }
    });
    long noPeersSince = 0;

    // Monitor download progress
    long lastStateUpdate = System.currentTimeMillis();
    long lastBytesValue = downloadState != null ? downloadState.getDownloadedBytes() : 0;
    long lastSpeedCalcTime = System.currentTimeMillis();
    long lastPeerDiscovery = System.currentTimeMillis();
    final boolean completeAtStart = pieceManager.isComplete();

    while (running.get() && !pieceManager.isComplete()) {
      try {
        Thread.sleep(1000);
        startDeferredPeers(executor, workers);

        // Update state periodically
        long now = System.currentTimeMillis();
        if (now - lastStateUpdate > STATE_SAVE_INTERVAL_MS) {
          if (downloadState != null) {
            changeStatus(DownloadState.DownloadStatus.DOWNLOADING);
          }
          lastStateUpdate = now;
        }

        // No peer at all after the first round: wait a while for the local network, then pause
        if (firstDiscoveryDone.get() && !discovering.get() && !peersEverFound.get()) {
          if (noPeersSince == 0) {
            noPeersSince = now;
            logger.warn("No peers discovered! Waiting for external peer sources...");
          } else if (now - noPeersSince > 30000) {
            logger.error("No peers available - cannot download without peers!");
            if (downloadState != null) {
              changeStatus(DownloadState.DownloadStatus.PAUSED);
            }
            dialer.interrupt();
            executor.shutdownNow();
            return;
          }
        } else {
          noPeersSince = 0;
        }

        // Periodic peer discovery: every 30 seconds, every 10 while few peers are connected
        long discoveryInterval = getConnectedPeerCount() < THIN_SWARM_PEERS ? 10000 : 30000;
        if (now - lastPeerDiscovery > discoveryInterval || localPeersArrived.getAndSet(false)) {
          logger.info("Periodic peer discovery...");
          startDiscoveryRound(take);
          lastPeerDiscovery = now;
        }

        syncUploadedBytes();

        // Update TUI with real values
        if (tui != null && downloadState != null) {
          long currentBytes = downloadState.getDownloadedBytes();
          long timeDiffMs = now - lastSpeedCalcTime;
          long bytesDiff = currentBytes - lastBytesValue;

          // Calculate download speed in bytes/sec
          long downloadSpeed = 0;
          if (timeDiffMs > 0) {
            downloadSpeed = (bytesDiff * 1000) / timeDiffMs;
            lastBytesValue = currentBytes;
            lastSpeedCalcTime = now;
          }

          tui.setDownloadedBytes(currentBytes);

          long connectedPeers = getConnectedPeerCount();

          // Display seeder count from tracker and connected seeders
          tui.setPeerCounts(connectedPeers, connectedSeeders.get());
          tui.setTrackerStats(totalSeeders.get(), totalLeechers.get());

          tui.setRates(downloadSpeed, getUploadRateBytesPerSec());
          tui.setUploadedBytes(getTotalUploadedBytes());

          // Display tracker statistics
          if (totalSeeders.get() > 0 || totalLeechers.get() > 0) {
            logger.debug("Tracker stats: %d seeders, %d leechers (connected: %d peers, %d seeders)",
                totalSeeders.get(), totalLeechers.get(), connectedPeers, connectedSeeders.get());
          }
        }

        // Every worker is done and nobody is waiting to be dialled: forget who was tried and ask again
        workers.removeIf(Future::isDone);
        if (workers.isEmpty() && deferredPeers.isEmpty() && firstDiscoveryDone.get() && !discovering.get()
            && !pieceManager.isComplete() && now - lastPeerDiscovery > 5000) {
          logger.info("All workers finished, rediscovering peers...");
          synchronized (peers) {
            peers.clear();
          }
          startDiscoveryRound(take);
          lastPeerDiscovery = now;
        }

      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
    }

    // Download complete
    if (pieceManager.isComplete()) {
      logger.info("Download complete!");
      if (!completeAtStart) {
        announceCompletedOnce();
      }
      if (downloadState != null) {
        boolean wasCompleted = downloadState.getStatus() == DownloadState.DownloadStatus.COMPLETED;
        changeStatus(DownloadState.DownloadStatus.COMPLETED);
        if (wasCompleted && completeAtStart && torrentFile != null) {
          // a restart that finds everything on disk: whoever waits for the data (a private share to decrypt) still
          // has to hear that it is there, as the first completion may have been cut off before it could act
          com.example.jtorrent.events.EventBus.getInstance().publish(
              new com.example.jtorrent.events.TorrentStateChangedEvent(torrentFile.infoHash(),
                  DownloadState.DownloadStatus.COMPLETED, DownloadState.DownloadStatus.COMPLETED));
        }
      }
    }

    // Cleanup
    dialer.interrupt();
    executor.shutdownNow();
    try {
      executor.awaitTermination(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void deferPeer(InetSocketAddress peerAddress) {
    if (running.get() && !deferredPeers.contains(peerAddress)) {
      deferredPeers.add(peerAddress);
    }
  }

  /** Give peers that were turned away at a connection limit another try now that slots may have freed up. */
  private void startDeferredPeers(ExecutorService executor, List<Future<?>> workers) {
    String torrentId = bytesToHex(torrentFile.infoHash());
    // dial only as many as there is room to connect at once: a candidate turned away at the half-open limit would
    // just come back a moment later
    while (!deferredPeers.isEmpty() && activeWorkers.get() < MAX_CONCURRENT_WORKERS
        && activeWorkers.get() - getConnectedPeerCount() < connectionManager.getMaxHalfOpen()
        && connectionManager.canAcceptMorePeers(torrentId)) {
      InetSocketAddress next = deferredPeers.poll();
      if (next == null) {
        break;
      }
      submitWorker(executor, workers, next);
    }
  }

  /** Fewer connected peers than this and discovery runs every 10 s instead of every 30. */
  private static final int THIN_SWARM_PEERS = 30;

  /**
   * Download pieces from a single peer.
   */
  private void downloadFromPeer(InetSocketAddress peerAddress) {
    PeerConnection peer = null;
    PeerStats stats = null;
    ActivePeer ownEntry = null;
    boolean isPeerSeeder = false;
    String torrentId = bytesToHex(torrentFile.infoHash());
    java.util.concurrent.atomic.AtomicBoolean halfOpen = new java.util.concurrent.atomic.AtomicBoolean();
    long connectionStartTime = System.currentTimeMillis();
    boolean learnedNoise = false;

    try {
      logger.info("Attempting to connect to peer: %s", peerAddress);
      com.example.jtorrent.perf.Timeline.shared().mark("connect-try", peerAddress.toString(), 0);

      if (isBanned(peerAddress)) {
        logger.debug("Not connecting to banned peer %s", peerAddress);
        return;
      }

      // Reserve a connection slot (global, per-torrent and half-open limits); retried later when none is free
      if (!connectionManager.beginConnect(torrentId)) {
        logger.debug("Peer limit reached for torrent, deferring %s", peerAddress);
        deferPeer(peerAddress);
        return;
      }
      halfOpen.set(true);

      peer = peerConnectionFactory.apply(torrentFile.infoHash(), getPeerId());
      peer.setClock(clock);
      peer.setBandwidthLimiter(bandwidthLimiter, torrentId);
      peer.setEncryptionMode(config.getEncryption());
      peer.useTransports(transports());
      if (isLinkSender(peerAddress)) {
        com.example.jtorrent.identity.NodeIdentity me = identity();
        if (me == null) {
          throw new IOException("No node identity to open an encrypted connection to the sender with");
        }
        peer.useNoise(me, linkSender);
      } else if (peerNodes.get(peerAddress) != null && !noiseRefused.contains(peerAddress)) {
        com.example.jtorrent.identity.NodeIdentity me = identity();
        if (me != null) {
          peer.useNoise(me, peerNodes.get(peerAddress));
          learnedNoise = true;
        }
      }
      stats = new PeerStats(peerAddress.toString(), peerAddress);

      java.net.Socket handed = senderPaths == null ? null : senderPaths.takePunched(peerAddress);
      if (handed != null) {
        peer.connectOver(handed, config.getConnectionTimeoutMs(), true);
      } else {
        peer.connect(peerAddress, config.getConnectionTimeoutMs());
      }
      if (peer.isNoise()) {
        noiseConnections.incrementAndGet();
      }
      if (peer.isUtp()) {
        utpConnections.incrementAndGet();
      }
      logger.info("Connected to peer: %s", peerAddress);
      com.example.jtorrent.perf.Timeline.shared().mark("connect-ok", peerAddress.toString(), System.currentTimeMillis() - connectionStartTime);

      // Perform handshake
      try {
        peer.handshake();
      } catch (Exception e) {
        logger.warn("Handshake failed with peer %s: %s", peerAddress, e.getMessage());
        if (stats != null) {
          stats.recordFailure();
        }
        if (peer != null) {
          try {
            peer.close();
          } catch (Exception ignored) {
          }
        }
        return;
      }

      if (!peer.isHandshakeComplete()) {
        logger.debug("Handshake not complete with peer: %s", peerAddress);
        if (stats != null) {
          stats.recordFailure();
        }
        if (peer != null) {
          try {
            peer.close();
          } catch (Exception ignored) {
          }
        }
        return;
      }

      com.example.jtorrent.perf.Timeline.shared().mark("handshake-ok", peerAddress.toString(), System.currentTimeMillis() - connectionStartTime);
      logger.info("Handshake successful with peer: %s, amChoking=%s, peerChoking=%s", peerAddress,
          peer.amChoking(), peer.peerChoking());

      // Register peer with connection manager
      boolean registered = connectionManager.registerPeer(peerAddress, peer, stats, torrentId);
      if (halfOpen.getAndSet(false)) {
        connectionManager.endConnect(torrentId);
      }
      if (!registered) {
        logger.debug("Failed to register peer %s (limits reached)", peerAddress);
        deferPeer(peerAddress);
        try {
          peer.close();
        } catch (Exception ignored) {
        }
        return;
      }

      // Register peer with choker for upload management
      String peerIdStr = peerAddress.toString();
      PeerStats chokerStats = choker.addPeer(peerIdStr);

      // *** CRITICAL: Register peer connection for UNCHOKE/CHOKE wire messages ***
      peerIdToConnection.put(peerIdStr, peer);
      beginExtensions(peer, peerAddress);

      stats.recordSuccess(System.currentTimeMillis() - connectionStartTime);

      // Wait for initial messages (BITFIELD, EXTENDED, etc.)
      // Modern clients may send EXTENDED first, then BITFIELD
      try {
        logger.debug("Waiting for initial messages from peer %s", peerAddress);
        int messagesReceived = 0;
        long deadline = System.currentTimeMillis() + 2000; // 2 second timeout

        while (System.currentTimeMillis() < deadline && messagesReceived < 5) {
          try {
            Message msg = peer.receive();
            if (msg != null) {
              messagesReceived++;

              if (msg.type() == Message.BITFIELD) {
                // Parse bitfield
                byte[] bitfieldBytes = msg.payload();
                java.util.BitSet bitfield = bytesToBitSet(bitfieldBytes, pieceManager.getPieceCount());
                peer.setPeerBitfield(bitfield, pieceManager.getPieceCount());

                isPeerSeeder = peer.isPeerSeeder();
                if (isPeerSeeder) {
                  connectedSeeders.incrementAndGet();
                  if (stats != null) {
                    stats.setSeeder(true);
                  }
                  logger.info("Peer %s is a SEEDER (has all %d pieces)",
                      peerAddress, pieceManager.getPieceCount());
                } else {
                  logger.info("Peer %s has %d/%d pieces",
                      peerAddress, bitfield.cardinality(), pieceManager.getPieceCount());
                }
                break; // Got bitfield, can proceed
              } else if (msg.type() == Message.EXTENDED) {
                logger.debug("Peer %s sent EXTENDED handshake", peerAddress);
                handleExtended(peer, peerAddress, msg);
                // Continue receiving to get BITFIELD
              } else if (msg.type() == Message.HAVE) {
                // Some peers send HAVE instead of BITFIELD
                byte[] payload = msg.payload();
                if (payload.length >= 4) {
                  int pieceIdx = java.nio.ByteBuffer.wrap(payload).getInt();
                  peer.updatePeerHasPiece(pieceIdx, pieceManager.getPieceCount());
                  logger.debug("Peer %s has piece %d", peerAddress, pieceIdx);
                }
              } else if (msg.type() == Message.UNCHOKE) {
                logger.info("Peer %s unchoked us", peerAddress);
                recordUnchokedByPeer(peerAddress);
              } else if (msg.type() == Message.CHOKE) {
                logger.debug("Peer %s is choking us", peerAddress);
              }
            }
          } catch (java.net.SocketTimeoutException e) {
            // Timeout is ok, break and continue
            break;
          }
        }

        // If no bitfield received, assume peer has nothing initially
        // They'll send HAVE messages for pieces they have
        if (peer.getPeerBitfield() == null) {
          logger.debug("No BITFIELD from peer %s, will build from HAVE messages", peerAddress);
        }
      } catch (Exception e) {
        logger.warn("Error receiving initial messages from peer %s: %s", peerAddress, e.getMessage());
      }

      // Send our bitfield if we have any pieces
      java.util.BitSet ourBitfield = pieceManager.getCompleteBitfield();
      if (ourBitfield.cardinality() > 0) {
        try {
          byte[] bitfieldBytes = bitSetToBytes(ourBitfield, pieceManager.getPieceCount());
          peer.send(new Message(Message.BITFIELD, bitfieldBytes));
          logger.debug("Sent BITFIELD to peer %s (%d pieces)", peerAddress, ourBitfield.cardinality());
        } catch (Exception e) {
          logger.debug("Failed to send BITFIELD: %s", e.getMessage());
        }
      }

      // Send interested message
      try {
        peer.send(new Message(Message.INTERESTED));
        logger.debug("Sent INTERESTED to peer %s", peerAddress);
      } catch (IOException e) {
        logger.warn("Failed to send INTERESTED to peer %s: %s", peerAddress, e.getMessage());
        if (peer != null) {
          try {
            peer.close();
          } catch (Exception ignored) {
          }
        }
        return;
      }

      // Wait for UNCHOKE before sending any REQUEST.
      // Many peers will close the connection if we request while choked.
      // Remote peers' choking algorithms typically run every 10-30 seconds,
      // so we need to wait longer than 10s to give them time to unchoke us.
      long unchokeDeadline = System.currentTimeMillis() + 60000; // 60s (increased from 10s)
      while (running.get() && peer.peerChoking() && System.currentTimeMillis() < unchokeDeadline) {
        try {
          Message msg = peer.receive();
          if (msg == null) {
            continue;
          }

          if (msg.type() == Message.UNCHOKE) {
            logger.info("Peer %s unchoked us", peerAddress);
            recordUnchokedByPeer(peerAddress);
            break;
          }

          if (msg.type() == Message.CHOKE) {
            logger.debug("Peer %s is still choking us", peerAddress);
          } else if (msg.type() == Message.KEEP_ALIVE) {
            // Ignore
          } else if (msg.type() == Message.HAVE) {
            byte[] payload = msg.payload();
            if (payload.length >= 4) {
              int pieceIdx = java.nio.ByteBuffer.wrap(payload).getInt();
              peer.updatePeerHasPiece(pieceIdx, pieceManager.getPieceCount());
            }
          } else if (msg.type() == Message.BITFIELD) {
            byte[] bitfieldBytes = msg.payload();
            java.util.BitSet bitfield = bytesToBitSet(bitfieldBytes, pieceManager.getPieceCount());
            peer.setPeerBitfield(bitfield, pieceManager.getPieceCount());

            isPeerSeeder = peer.isPeerSeeder();
            if (isPeerSeeder) {
              connectedSeeders.incrementAndGet();
              logger.info("Peer %s is a SEEDER (has all %d pieces)",
                  peerAddress, pieceManager.getPieceCount());
            }
          } else if (msg.type() == Message.EXTENDED) {
            handleExtended(peer, peerAddress, msg);
          }
        } catch (java.net.SocketTimeoutException e) {
          // Timeout is normal; keep waiting a bit
        } catch (java.io.EOFException | java.net.SocketException e) {
          logger.debug("Peer %s disconnected while waiting for UNCHOKE: %s", peerAddress, e.getMessage());
          try {
            peer.close();
          } catch (Exception ignored) {
          }
          return;
        } catch (Exception e) {
          logger.debug("Error while waiting for UNCHOKE from %s: %s", peerAddress, e.getMessage());
          try {
            peer.close();
          } catch (Exception ignored) {
          }
          return;
        }
      }

      if (peer.peerChoking()) {
        logger.debug("Peer %s never unchoked us; moving on", peerAddress);
        try {
          peer.close();
        } catch (Exception ignored) {
        }
        return;
      }

      // SUCCESS: peer unchoked us, now set reasonable socket timeout
      try {
        peer.setSocketTimeout(5000); // 5 second timeout to handle network latency
      } catch (IOException e) {
        logger.debug("Failed to set socket timeout: %s", e.getMessage());
      }

      logger.info("Starting download from peer %s", peerAddress);

      // Send UNCHOKE to peer for reciprocity (so they'll upload to us)
      try {
        peer.send(new Message(Message.UNCHOKE));
        logger.debug("Sent UNCHOKE to peer %s (reciprocity)", peerAddress);
      } catch (IOException e) {
        logger.debug("Failed to send UNCHOKE: %s", e.getMessage());
      }

      // Register as active peer for scheduler
      ActivePeer activePeer = new ActivePeer(peerAddress, peer, stats);
      registerActivePeer(peerAddress, activePeer);
      ownEntry = activePeer;
      failedPeers.answered(peerAddress);
      onPeerHandshakeComplete(peerAddress);
      publishPeerConnected(peerAddress, peer);
      if (isLinkSender(peerAddress)) {
        senderPathUp(peerAddress, peer);
      }

      // Download pieces - timeout after 5 minutes per peer
      long startTime = System.currentTimeMillis();
      int blocksDownloaded = 0;
      final long maxTime = 300000; // 5 minutes per peer
      long lastSuccessTime = System.currentTimeMillis();
      final long maxIdleTime = 30000; // 30 seconds without progress = move on

      // Track peer stats
      transferStats.recordPeerConnected();

      while (running.get() && !pieceManager.isComplete()) {
        long elapsed = System.currentTimeMillis() - startTime;
        if (elapsed > maxTime) {
          logger.debug("Peer %s max time exceeded (%dms), downloaded %d blocks",
              peerAddress, elapsed, blocksDownloaded);
          break;
        }

        // Check for idle timeout (disconnect slow/dead peers)
        if (blocksDownloaded > 0 && System.currentTimeMillis() - lastSuccessTime > maxIdleTime) {
          logger.debug("Peer %s idle for %dms, disconnecting (downloaded %d blocks)",
              peerAddress, System.currentTimeMillis() - lastSuccessTime, blocksDownloaded);
          transferStats.recordPeerFailed();
          break;
        }

        // Disconnect if peer delivered 0 bytes after 60 seconds
        if (blocksDownloaded == 0 && elapsed > 60000) {
          logger.debug("Peer %s delivered 0 blocks in 60s, disconnecting", peerAddress);
          transferStats.recordPeerFailed();
          break;
        }

        try {
          // NOTE: Request issuing is now handled by RequestScheduler.tick()
          // This loop only receives and processes messages

          // Check for incoming messages
          boolean handledMessage = false;
          try {
            Message incomingMsg = peer.receive();
            if (incomingMsg != null) {
              handledMessage = true;

              if (incomingMsg.type() == Message.PIECE) {
                // SUCCESS! We got a piece block
                byte[] piecePayload = incomingMsg.payload();
                if (piecePayload.length >= 8) {
                  java.nio.ByteBuffer payloadBuf = java.nio.ByteBuffer.wrap(piecePayload);
                  int pieceIndex = payloadBuf.getInt();
                  int offset = payloadBuf.getInt();
                  int blockSize = piecePayload.length - 8;

                  try {
                    // Handle piece data
                    handlePieceData(incomingMsg, pieceIndex, peerAddress);
                    blocksDownloaded++;
                    lastSuccessTime = System.currentTimeMillis();

                    // Learn how long the peer takes, then mark the request fulfilled in the tracker
                    requestScheduler.blockReceived(peerAddress, pieceIndex, offset, blockSize);
                    cancelDuplicateRequests(requestTracker.fulfillBlock(pieceIndex, offset, peerAddress), pieceIndex,
                        offset, blockSize);

                    // Record success for peer scoring
                    activePeer.recordSuccess();

                    // Update stats
                    if (stats != null) {
                      stats.recordDownload(blockSize);
                      stats.recordSuccess(50); // Assume 50ms latency
                    }

                    // Update choker stats for tit-for-tat
                    if (chokerStats != null) {
                      chokerStats.recordDownload(blockSize);
                    }

                    // Update download state
                    if (downloadState != null) {
                      long currentDownloaded = downloadState.getDownloadedBytes();
                      downloadState.setDownloadedBytes(currentDownloaded + blockSize);
                    }

                    // Update transfer stats (aggregated logging)
                    transferStats.recordDownload(blockSize);

                    // A block arrived, so this peer has room: top its queue up now rather than at the next tick
                    requestScheduler.refill(activePeer);

                  } catch (Exception e) {
                    logger.warn("Failed to handle PIECE data: %s", e.getMessage());
                    if (stats != null) {
                      stats.recordFailure();
                    }
                    activePeer.recordFailure();
                  }
                }

              } else if (incomingMsg.type() == Message.UNCHOKE) {
                logger.debug("Peer %s unchoked us (during download)", peerAddress);
                recordUnchokedByPeer(peerAddress);

              } else if (incomingMsg.type() == Message.CHOKE) {
                logger.debug("Peer %s choked us during download", peerAddress);
                // Cancel pending requests for this peer
                requestTracker.cancelPeerRequests(peerAddress);
                Thread.sleep(500); // Wait before retrying

              } else if (incomingMsg.type() == Message.HAVE) {
                // Update peer's bitfield
                byte[] havePayload = incomingMsg.payload();
                if (havePayload.length >= 4) {
                  int pieceIdx = java.nio.ByteBuffer.wrap(havePayload).getInt();
                  peer.updatePeerHasPiece(pieceIdx, pieceManager.getPieceCount());

                  // Check if peer just became a seeder
                  if (!isPeerSeeder && peer.isPeerSeeder()) {
                    isPeerSeeder = true;
                    connectedSeeders.incrementAndGet();
                    if (stats != null) {
                      stats.setSeeder(true);
                    }
                    logger.info("Peer %s is now a SEEDER (completed all pieces)", peerAddress);
                  }
                }

              } else if (incomingMsg.type() == Message.REQUEST) {
                // INCOMING REQUEST FROM PEER - they want a block from us!
                byte[] reqPayload = incomingMsg.payload();
                if (reqPayload != null && reqPayload.length >= 12) {
                  java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(reqPayload);
                  int pieceIdx = buf.getInt();
                  int offset = buf.getInt();
                  int length = buf.getInt();

                  logger.info("[UPLOAD-REQUEST] Peer %s requested piece=%d offset=%d len=%d",
                      peerAddress, pieceIdx, offset, length);

                  // Track upload request
                  transferStats.recordUploadRequest();

                  // *** FIXED: Check if we've actually sent UNCHOKE to this peer ***
                  boolean shouldSend = currentlyUnchokedPeers.contains(peerIdStr);
                  if (!shouldSend) {
                    logger.debug("Not sending to %s - peer is CHOKED (no UNCHOKE sent)", peerAddress);
                  }

                  if (shouldSend) {
                    // Use UploadHandler to send piece
                    boolean sent = uploadHandler.sendPiece(peer, peerAddress, pieceIdx, offset, length,
                        stats, chokerStats);
                    if (sent) {
                      logger.info("[UPLOAD] Sent piece=%d offset=%d len=%d to %s",
                          pieceIdx, offset, length, peerAddress);
                    }
                  }
                }

              } else if (incomingMsg.type() == Message.EXTENDED) {
                handleExtended(peer, peerAddress, incomingMsg);

              } else if (incomingMsg.type() == Message.KEEP_ALIVE) {
                // Ignore keep-alive

              } else if (incomingMsg.type() == Message.INTERESTED) {
                logger.info("[PEER-INTERESTED] Peer %s is INTERESTED in us", peerAddress);
                if (chokerStats != null) {
                  chokerStats.setPeerInterested(true);
                  logger.info(
                      "[PEER-INTERESTED] Peer %s marked as interested (choked=%s), will be unchoked in next choking cycle",
                      peerAddress, chokerStats.isChoked());
                }

              } else if (incomingMsg.type() == Message.NOT_INTERESTED) {
                logger.info("[PEER-NOT-INTERESTED] Peer %s is NOT_INTERESTED in us", peerAddress);
                if (chokerStats != null) {
                  chokerStats.setPeerInterested(false);
                }
              }
            }
          } catch (java.net.SocketTimeoutException e) {
            // Timeout - no message available, continue
            logger.debug("Socket timeout for peer %s, continuing", peerAddress);
          } catch (java.io.EOFException | java.net.SocketException e) {
            logger.info("Peer %s disconnected: %s", peerAddress, e.getMessage());
            break;
          } catch (java.io.IOException e) {
            // Stream might be out of sync after a block, but we can recover
            if (blocksDownloaded > 0) {
              logger.debug("Peer %s IO error (stream may be out of sync, continuing): %s", peerAddress, e.getMessage());
              Thread.sleep(100);
              continue;
            } else {
              logger.warn("Peer %s IO error (no blocks yet): %s", peerAddress, e.getMessage());
              break;
            }
          }

          // A pause only when nothing arrived: pausing after every message capped a connection at about 200 blocks
          // (3 MiB) a second however fast the link was
          if (!handledMessage) {
            Thread.sleep(5);
          }

        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        } catch (Exception e) {
          logger.warn("Error in download loop with peer %s: %s", peerAddress, e.getMessage());
          Thread.sleep(100);
        }
      }

      logger.info("Finished with peer %s (downloaded %d blocks in %dms)", peerAddress,
          blocksDownloaded, System.currentTimeMillis() - startTime);
      requestScheduler.peerGone(peerAddress);

      try {
        peer.close();
      } catch (Exception ignored) {
      }
    } catch (

    Exception e) {
      logger.warn("Failed to connect to peer %s: %s", peerAddress, e.getMessage());
      com.example.jtorrent.perf.Timeline.shared().mark(e instanceof java.net.SocketTimeoutException ? "connect-timeout" : "connect-fail",
          peerAddress.toString(), System.currentTimeMillis() - connectionStartTime);
      if (learnedNoise && peer != null && !peer.isNoise()) {
        // the node that named itself did not answer Noise (it moved, or lied): dial it as any other peer from now on
        noiseRefused.add(peerAddress);
        peerNodes.remove(peerAddress);
      }
      if (peer == null || !peer.isConnected()) {
        failedPeers.failed(peerAddress, clock.getAsLong());
        askForHolepunch(peerAddress);
      }
      if (peer != null) {
        try {
          peer.close();
        } catch (Exception ignored) {
        }
      }
    } finally {
      // Remove this connection's own entry (a newer connection from the same address may have replaced it) and
      // give back the blocks that were asked of it.
      boolean stillOurs = releaseActivePeer(peerAddress, ownEntry);
      if (stillOurs) {
        onPeerDisconnected(peerAddress);
        if (ownEntry != null && isLinkSender(peerAddress)) {
          senderPathDown(peerAddress);
        }
      }

      // Clean shutdown - remove from connection manager
      String peerIdStr = peerAddress.toString();
      if (connectionManager != null) {
        if (halfOpen.getAndSet(false)) {
          connectionManager.endConnect(torrentId);
        }
        connectionManager.removePeer(peerAddress, "worker finished");
      }

      // Remove from choker
      if (choker != null) {
        choker.removePeer(peerIdStr);
      }

      // *** CRITICAL: Clean up peer connection mapping ***
      peerIdToConnection.remove(peerIdStr);
      currentlyUnchokedPeers.remove(peerIdStr);

      // Decrement seeder count if peer was a seeder
      if (isPeerSeeder) {
        connectedSeeders.decrementAndGet();
      }

      // Ensure peer connection is closed
      if (peer != null) {
        try {
          peer.close();
        } catch (Exception e) {
          logger.debug("Error closing peer %s: %s", peerAddress, e.getMessage());
        }
      }
    }
  }

  /** One lock per piece: two connections delivering the same block must not both complete (and announce) it. */
  private final java.util.concurrent.ConcurrentHashMap<Integer, java.util.concurrent.locks.ReentrantLock> pieceLocks =
      new java.util.concurrent.ConcurrentHashMap<>();

  /**
   * Handle received piece data. Blocks of different pieces are handled in parallel; blocks of one piece one at a time,
   * so that in the end game, when the same last block arrives from two connections together, the piece is verified
   * and announced once.
   */
  private void handlePieceData(Message msg, int pieceIndex, InetSocketAddress from) throws Exception {
    byte[] payload = msg.payloadArray(); // the bytes as they were read: the block is not copied
    int start = msg.payloadOffset();
    int size = payload.length - start;
    if (size < 8)
      return;

    java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(payload, start, size);
    int index = buf.getInt();
    int begin = buf.getInt();

    if (index != pieceIndex)
      return;

    java.util.concurrent.locks.ReentrantLock lock = pieceLocks.computeIfAbsent(pieceIndex,
        k -> new java.util.concurrent.locks.ReentrantLock());
    BlockWriter writer = blockWriter;
    lock.lock();
    try {
      // A duplicate block of a piece that is already verified must not be verified and announced again
      if (pieceManager.getPieceState(pieceIndex) == PieceState.COMPLETE || pieceManager.hasBlock(pieceIndex, begin)
          || (writer != null && writer.isPending(pieceIndex, begin))) {
        duplicateBlocks.incrementAndGet();
        return;
      }
      pieceContributors.computeIfAbsent(pieceIndex, k -> ConcurrentHashMap.newKeySet()).add(from);
    } finally {
      lock.unlock();
    }

    // Written behind this thread: it goes back to reading from the network. It waits here only when the disk is so far
    // behind that the queue is full. (Not under the piece lock: the writer's completion takes that lock.)
    if (writer != null && writer.submit(pieceIndex, begin, payload, start + 8, size - 8,
        failure -> blockWritten(pieceIndex, begin, failure))) {
      return;
    }
    if (diskManager != null) {
      diskManager.writeBlock(pieceIndex, begin, payload, start + 8, size - 8);
    }
    blockWritten(pieceIndex, begin, null);
  }

  /** A block is on disk (or could not be written): mark it, and give a finished piece to the hash workers. */
  private void blockWritten(int pieceIndex, int begin, IOException failure) {
    if (failure != null) {
      // not marked, so it is asked for again
      logger.warn("Could not write block %d:%d: %s", pieceIndex, begin, failure.getMessage());
      return;
    }
    java.util.concurrent.locks.ReentrantLock lock = pieceLocks.computeIfAbsent(pieceIndex,
        k -> new java.util.concurrent.locks.ReentrantLock());
    boolean pieceComplete;
    lock.lock();
    try {
      pieceComplete = pieceManager.markBlockReceived(pieceIndex, begin);
    } finally {
      lock.unlock();
    }
    if (pieceComplete) {
      ExecutorService hashers = hashPool;
      if (hashers == null) {
        completePiece(pieceIndex);
      } else {
        try {
          hashers.execute(() -> completePiece(pieceIndex));
        } catch (java.util.concurrent.RejectedExecutionException e) {
          completePiece(pieceIndex); // stopping: do it here rather than lose the piece
        }
      }
    }
  }

  /** Verify a piece whose blocks are all on disk, then mark it complete and tell the peers; or reset it if it is wrong. */
  private void completePiece(int pieceIndex) {
    java.util.concurrent.locks.ReentrantLock lock = pieceLocks.computeIfAbsent(pieceIndex,
        k -> new java.util.concurrent.locks.ReentrantLock());
    lock.lock();
    try {
      if (pieceManager.getPieceState(pieceIndex) == PieceState.COMPLETE) {
        return; // two copies of the last block were written: the first verification did it
      }
      logger.info("All blocks received for piece %d, verifying...", pieceIndex);

      // Verify the piece
      if (pieceVerifier != null) {
        try {
          boolean valid = pieceVerifier.verifyPiece(pieceIndex);
          if (valid) {
            pieceManager.setPieceState(pieceIndex, PieceState.COMPLETE);
            PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.PIECES_VERIFIED);
            logger.info("✓ Piece %d verified and marked COMPLETE", pieceIndex);
            blamePieceContributors(pieceIndex, true);
            announcePiece(pieceIndex, true);

            // Update download state
            if (downloadState != null) {
              downloadState.markPieceComplete(pieceIndex);
            }

            // CRITICAL: Broadcast HAVE message to ALL connected peers
            broadcastHaveMessage(pieceIndex);
          } else {
            logger.warn("✗ Piece %d verification FAILED (failure #%d) - will re-download", pieceIndex,
                verificationFailures.incrementAndGet());
            pieceManager.setPieceState(pieceIndex, PieceState.MISSING);
            requestScheduler.pieceReset(pieceIndex);
            PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.PIECES_FAILED);
            blamePieceContributors(pieceIndex, false);
            announcePiece(pieceIndex, false);
          }
        } catch (Exception e) {
          logger.error("Error verifying piece %d: %s", pieceIndex, e.getMessage());
          pieceManager.setPieceState(pieceIndex, PieceState.MISSING);
          requestScheduler.pieceReset(pieceIndex);
        }
      } else {
        // No verifier available, mark as complete without verification
        pieceManager.setPieceState(pieceIndex, PieceState.COMPLETE);
        logger.warn("Piece %d marked COMPLETE without verification (no verifier)", pieceIndex);

        if (downloadState != null) {
          downloadState.markPieceComplete(pieceIndex);
        }

        // CRITICAL: Broadcast HAVE message to ALL connected peers
        broadcastHaveMessage(pieceIndex);
      }
    } finally {
      lock.unlock();
    }
    if (pieceManager.isComplete()) {
      releaseDownloadConnections();
    }
  }

  /**
   * The last piece was verified on a hash thread, where the workers cannot see it: close the connections we
   * downloaded over so their workers end and the connection slots are free again (peers that connected to us stay).
   */
  private void releaseDownloadConnections() {
    for (ActivePeer peer : List.copyOf(activePeers.values())) {
      try {
        peer.getConnection().close();
      } catch (RuntimeException e) {
        logger.debug("[DOWNLOAD] closing %s after completion: %s", peer.getAddress(), e.getMessage());
      }
    }
  }

  /**
   * Convert bytes to hex string.
   */
  private static String bytesToHex(byte[] bytes) {
    StringBuilder sb = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      sb.append(String.format("%02x", b & 0xFF));
    }
    return sb.toString();
  }

  /**
   * Convert byte array to BitSet for bitfield handling.
   *
   * @param bytes     the byte array
   * @param numPieces total number of pieces
   * @return BitSet representation
   */
  private java.util.BitSet bytesToBitSet(byte[] bytes, int numPieces) {
    java.util.BitSet bitset = new java.util.BitSet(numPieces);
    for (int i = 0; i < numPieces && i < bytes.length * 8; i++) {
      int byteIndex = i / 8;
      int bitIndex = 7 - (i % 8);
      if ((bytes[byteIndex] & (1 << bitIndex)) != 0) {
        bitset.set(i);
      }
    }
    return bitset;
  }

  /**
   * Convert BitSet to byte array for bitfield messages.
   *
   * @param bitset    the BitSet
   * @param numPieces total number of pieces
   * @return byte array representation
   */
  private byte[] bitSetToBytes(java.util.BitSet bitset, int numPieces) {
    int numBytes = (numPieces + 7) / 8;
    byte[] bytes = new byte[numBytes];
    for (int i = 0; i < numPieces; i++) {
      if (bitset.get(i)) {
        int byteIndex = i / 8;
        int bitIndex = 7 - (i % 8);
        bytes[byteIndex] |= (1 << bitIndex);
      }
    }
    return bytes;
  }

  /**
   * Broadcast HAVE message to all connected peers when a piece is completed.
   * This is CRITICAL for upload functionality - peers need to know we have pieces
   * they might want so they can express INTEREST.
   *
   * @param pieceIndex the completed piece index
   */
  private void broadcastHaveMessage(int pieceIndex) {
    // Create HAVE message payload (4-byte big-endian piece index)
    byte[] payload = new byte[4];
    payload[0] = (byte) ((pieceIndex >> 24) & 0xFF);
    payload[1] = (byte) ((pieceIndex >> 16) & 0xFF);
    payload[2] = (byte) ((pieceIndex >> 8) & 0xFF);
    payload[3] = (byte) (pieceIndex & 0xFF);
    Message haveMsg = new Message(Message.HAVE, payload);

    int sentCount = 0;
    int failCount = 0;

    // Broadcast to all peers in peerIdToConnection map
    for (Map.Entry<String, PeerConnection> entry : peerIdToConnection.entrySet()) {
      try {
        PeerConnection conn = entry.getValue();
        if (conn != null && conn.isConnected()) {
          conn.send(haveMsg);
          sentCount++;
        }
      } catch (Exception e) {
        failCount++;
        logger.debug("[HAVE] Failed to send HAVE for piece %d to %s: %s",
            pieceIndex, entry.getKey(), e.getMessage());
      }
    }

    if (sentCount > 0) {
      logger.info("[UPLOAD] Broadcast HAVE for piece %d to %d peer(s)%s",
          pieceIndex, sentCount, failCount > 0 ? " (" + failCount + " failed)" : "");
    }
  }

  /**
   * Upload rate over the sliding window, from bytes actually sent to peers.
   *
   * @return upload rate in bytes/sec
   */
  @Override
  public long getUploadRateBytesPerSec() {
    TransferStats stats = transferStats;
    return stats != null ? stats.getUploadRateBytesPerSec() : 0;
  }

  /**
   * Download rate over the sliding window, from blocks actually received.
   *
   * @return download rate in bytes/sec
   */
  @Override
  public long getDownloadRateBytesPerSec() {
    TransferStats stats = transferStats;
    return stats != null ? stats.getDownloadRateBytesPerSec() : 0;
  }

  /**
   * Total bytes actually uploaded to peers.
   *
   * @return total uploaded bytes
   */
  @Override
  public long getTotalUploadedBytes() {
    TransferStats stats = transferStats;
    if (stats != null) {
      return stats.getUploadedBytes();
    }
    DownloadState persisted = downloadState;
    return persisted != null ? persisted.getUploadedBytes() : 0;
  }

  /**
   * Total bytes received from peers, duplicates included (what the connections carried).
   *
   * @return total received bytes
   */
  public long getTotalDownloadedBytes() {
    TransferStats stats = transferStats;
    if (stats != null) {
      return stats.getDownloadedBytes();
    }
    DownloadState persisted = downloadState;
    return persisted != null ? persisted.getDownloadedBytes() : 0;
  }

  /** Copy the live uploaded total into the persisted state (called before every save). */
  private void syncUploadedBytes() {
    TransferStats stats = transferStats;
    DownloadState state = downloadState;
    if (stats != null && state != null) {
      stats.persistInto(state);
    }
  }

  /**
   * Check if session is running.
   *
   * @return true if running
   */
  public boolean isRunning() {
    return running.get();
  }

  /**
   * Check if download completed.
   *
   * @return true if completed
   */
  public boolean isCompleted() {
    return completed.get();
  }

  /**
   * Get download state for progress tracking.
   *
   * @return download state or null if not initialized
   */
  public DownloadState getDownloadState() {
    return downloadState;
  }

  /**
   * Where the torrent's files are saved.
   *
   * @return the download directory
   */
  public Path getOutputDirectory() {
    return outputDir;
  }

  /**
   * The folder that directly holds the torrent's files: the output directory, or the root folder inside it.
   *
   * @return the content directory, or the output directory before the session has started
   */
  public Path getContentDirectory() {
    Path dir = contentDir;
    return dir != null ? dir : outputDir;
  }

  /**
   * Get torrent file metadata.
   *
   * @return torrent file or null if not loaded
   */
  public TorrentFile getTorrentFile() {
    return torrentFile;
  }

  /**
   * Tracker-reported seeders (from last successful announce).
   */
  public int getTrackerSeeders() {
    return Math.toIntExact(totalSeeders.get());
  }

  /**
   * Tracker-reported leechers (from last successful announce).
   */
  public int getTrackerLeechers() {
    return Math.toIntExact(totalLeechers.get());
  }

  /**
   * Record that a peer finished the BitTorrent handshake.
   *
   * @param address peer address
   */
  public void onPeerHandshakeComplete(InetSocketAddress address) {
    handshakenPeers.add(address);
  }

  /**
   * Record that a handshaken peer is gone.
   *
   * @param address peer address
   */
  public void onPeerDisconnected(InetSocketAddress address) {
    if (!handshakenPeers.remove(address)) {
      return;
    }
    PerformanceMetrics.shared().incrementCounter(PerformanceMetrics.PEERS_DISCONNECTED);
    if (torrentFile != null) {
      com.example.jtorrent.events.EventBus.getInstance().publish(
          new com.example.jtorrent.events.PeerDisconnectedEvent(torrentFile.infoHash(), address,
              running.get() ? "connection closed" : "session stopped"));
    }
  }

  /**
   * Connected peers currently registered as active.
   */
  @Override
  public int getConnectedPeerCount() {
    return handshakenPeers.size();
  }

  /**
   * Connected peers that appear to be seeders (have all pieces).
   */
  public int getConnectedSeederCount() {
    return Math.toIntExact(connectedSeeders.get());
  }

  /**
   * Snapshot of currently active peers.
   */
  public List<ActivePeer> getActivePeersSnapshot() {
    List<ActivePeer> snapshot = new ArrayList<>();
    if (activePeers != null) {
      snapshot.addAll(activePeers.values());
    }
    snapshot.addAll(inboundPeers.values());
    return snapshot;
  }

  /**
   * Snapshot of completed pieces for this session (best-effort).
   */
  public BitSet getCompletedPiecesSnapshot() {
    if (downloadState == null) {
      return new BitSet();
    }
    return downloadState.getCompletedPieces();
  }

  /**
   * Force recheck all pieces by verifying against hashes.
   * This should be called when the session is stopped.
   * 
   * @return number of valid pieces found, or -1 if recheck failed
   */
  public int forceRecheck() {
    if (running.get()) {
      logger.warn("Cannot recheck while session is running. Stop the session first.");
      return -1;
    }

    if (torrentFile == null) {
      logger.warn("Cannot recheck: torrent metadata not loaded");
      return -1;
    }

    if (pieceManager == null || diskManager == null) {
      logger.warn("Cannot recheck: storage not initialized");
      return -1;
    }

    logger.info("Starting force recheck of all pieces...");
    diskManager.reopen(); // the session is stopped, which closed the files for good; this check is asked for
    if (requestScheduler != null) {
      requestScheduler.resetAll();
    }

    try {
      // Convert List<byte[]> pieces to concatenated byte array
      List<byte[]> piecesList = torrentFile.pieces();
      byte[] pieceHashes = new byte[piecesList.size() * 20];
      for (int i = 0; i < piecesList.size(); i++) {
        System.arraycopy(piecesList.get(i), 0, pieceHashes, i * 20, 20);
      }

      // Create a piece verifier
      PieceVerifier verifier = new PieceVerifier(diskManager, pieceManager, pieceHashes);

      int validPieces = verifier.recheckAllPieces();

      // Update download state
      if (downloadState != null) {
        // The recheck is the truth: record the pieces that verified and forget the ones that did not
        for (int i = 0; i < pieceManager.getPieceCount(); i++) {
          if (pieceManager.getPieceState(i) == PieceState.COMPLETE) {
            downloadState.markPieceComplete(i);
          } else {
            downloadState.markPieceMissing(i);
          }
        }

        // Recalculate downloaded bytes
        long downloadedBytes = 0;
        for (int i = 0; i < pieceManager.getPieceCount(); i++) {
          if (pieceManager.getPieceState(i) == PieceState.COMPLETE) {
            downloadedBytes += pieceManager.getPieceLength(i);
          }
        }
        downloadState.setDownloadedBytes(downloadedBytes);

        // Save state
        Path stateFile = Paths.get(config.getStateDirectory(), downloadState.getStateFileName());
        syncUploadedBytes();
          downloadState.save(stateFile);
      }

      logger.info("Force recheck complete: %d/%d pieces valid", validPieces, pieceManager.getPieceCount());
      return validPieces;

    } catch (Exception e) {
      logger.error("Force recheck failed: %s", e.getMessage());
      return -1;
    } finally {
      // the recheck reopened the files to read them; a stopped session must not keep them open
      try {
        diskManager.closeForGood();
      } catch (IOException e) {
        logger.error("Failed to close disk manager after recheck", e);
      }
    }
  }

  /**
   * Force reannounce to all trackers immediately.
   * Useful for refreshing peer list.
   * 
   * @return number of new peers discovered, or -1 if reannounce failed
   */
  public int forceReannounce() {
    if (torrentFile == null) {
      logger.warn("Cannot reannounce: torrent metadata not loaded");
      return -1;
    }

    // Collect all tracker URLs
    Set<String> allTrackers = new LinkedHashSet<>();

    // Add primary announce URL
    if (torrentFile.primaryAnnounce() != null) {
      allTrackers.add(torrentFile.primaryAnnounce().toString());
    }

    // Add announce list URLs
    if (torrentFile.announceList() != null) {
      for (URI uri : torrentFile.announceList()) {
        allTrackers.add(uri.toString());
      }
    }

    // Add fallback trackers
    if (fallbackTrackers) {
      allTrackers.addAll(getFallbackTrackers());
    }

    if (allTrackers.isEmpty()) {
      logger.warn("No trackers configured for reannounce");
      return 0;
    }

    logger.info("Reannouncing to %d tracker(s)...", allTrackers.size());

    // Thread-safe peer collection
    Set<InetSocketAddress> newPeers = ConcurrentHashMap.newKeySet();

    // Query all trackers in parallel
    ExecutorService executor = Executors.newFixedThreadPool(Math.min(allTrackers.size(), 4));
    List<Future<Void>> futures = new ArrayList<>();

    for (String trackerUrl : allTrackers) {
      Future<Void> future = executor.submit(() -> {
        try {
          List<PeerEndpoint> peers = queryTracker(trackerUrl, true);
          for (PeerEndpoint peer : peers) {
            newPeers.add(peer.address());
          }
          logger.info("Tracker %s responded with %d peer(s)", trackerUrl, peers.size());
        } catch (Exception e) {
          logger.warn("Tracker %s failed: %s", trackerUrl, e.getMessage());
        }
        return null;
      });
      futures.add(future);
    }

    // Wait for all tracker queries to complete (with timeout)
    executor.shutdown();
    try {
      executor.awaitTermination(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }

    // Note: New peers discovered will be picked up by the regular peer discovery
    // loop
    // when the session is running. We just report how many we found.

    logger.info("Force reannounce complete: found %d unique peer(s)", newPeers.size());
    return newPeers.size();
  }

  /**
   * Get the torrent name (from metadata or filename).
   */
  public String getName() {
    if (torrentFile != null && torrentFile.name() != null) {
      return torrentFile.name();
    }
    if (input != null) {
      String path = input.getPath();
      if (path != null) {
        int lastSlash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
      }
    }
    return "Unknown";
  }

  /**
   * Get current seed ratio (uploaded / downloaded).
   */
  public double getSeedRatio() {
    if (downloadState == null) {
      return 0.0;
    }
    long downloaded = downloadState.getDownloadedBytes();
    if (downloaded == 0) {
      return 0.0;
    }
    long uploaded = transferStats != null ? transferStats.getUploadedBytes() : 0;
    return (double) uploaded / downloaded;
  }

  /**
   * Get seeding time in milliseconds.
   */
  public long getSeedingTime() {
    if (downloadState == null) {
      return 0;
    }
    return downloadState.getSeedingTime();
  }

  /**
   * Check if download is complete (all pieces verified).
   */
  public boolean isComplete() {
    if (pieceManager == null) {
      return false;
    }
    return pieceManager.isComplete();
  }
}
