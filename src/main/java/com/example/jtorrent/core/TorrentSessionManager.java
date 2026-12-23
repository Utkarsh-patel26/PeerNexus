package com.example.jtorrent.core;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.TorrentAddedEvent;
import com.example.jtorrent.events.TorrentRemovedEvent;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.scheduler.BandwidthLimiter;
import com.example.jtorrent.scheduler.PeerConnectionManager;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class TorrentSessionManager {

    private static final Logger logger = Logger.getLogger(TorrentSessionManager.class);

    private final Config config;
    private final Map<String, TorrentSession> sessions = new ConcurrentHashMap<>();
    private final PayloadReservations payloads = new PayloadReservations();
    private final ExecutorService executor;
    private java.util.Set<String> lastNetworkAddresses;
    private volatile boolean closed; // shutdown also prevents a concurrent listener restart
    private final EventBus eventBus;
    private final BandwidthLimiter bandwidthLimiter;
    private final PeerConnectionManager connectionManager;
    private InboundListener listener;
    private boolean listenerRequested;
    private final TorrentQueueManager queue;
    private final java.util.concurrent.ScheduledExecutorService queueTicker = java.util.concurrent.Executors
            .newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "Queue-Manager");
                t.setDaemon(true);
                return t;
            });

    private volatile com.example.jtorrent.persistence.DownloadList downloadList;
    private final java.util.List<java.util.function.Consumer<String>> removalListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    // Order explicit queue changes and their saved pause flags without blocking scheduler ticks on file I/O.
    private final java.util.concurrent.locks.ReentrantLock commands = new java.util.concurrent.locks.ReentrantLock();

    public TorrentSessionManager(Config config) {
        this(config, new BandwidthLimiter(config.getMaxUploadBytesPerSec(), config.getMaxDownloadBytesPerSec()));
    }

    /**
     * Create a manager whose speed limits are enforced by the given limiter (one with its own clock and way of
     * waiting, so the limits can be measured without real time passing).
     *
     * @param config settings
     * @param limiter the limiter every torrent shares
     */
    public TorrentSessionManager(Config config, BandwidthLimiter limiter) {
        this.config = config;
        this.bandwidthLimiter = limiter;
        this.connectionManager = new PeerConnectionManager(new com.example.jtorrent.core.PeerScoring(
                config.getMaxCorruptPieces(), this::banEverywhere));
        this.connectionManager.setMaxGlobalPeers(config.getMaxGlobalPeers());
        this.executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "TorrentSession-Worker");
            t.setDaemon(true);
            return t;
        });
        this.eventBus = EventBus.getInstance();
        this.queue = new TorrentQueueManager(config::getMaxActiveDownloads, config::getMaxActiveSeeds,
                config::getMaxActiveTorrents, System::currentTimeMillis);
        queueTicker.scheduleWithFixedDelay(queue::process, 2, 2, java.util.concurrent.TimeUnit.SECONDS);
        queueTicker.scheduleWithFixedDelay(this::checkNetwork, 5, 5, java.util.concurrent.TimeUnit.SECONDS);
    }

    // Signal active runs only. Requesting a queue slot here would undo a user pause.
    private void checkNetwork() {
        if (sessions.values().stream().noneMatch(TorrentSession::isRunning)) {
            lastNetworkAddresses = null;
            return;
        }
        try {
            var current = com.example.jtorrent.relay.NetworkWatcher.systemAddresses();
            if (lastNetworkAddresses != null && !lastNetworkAddresses.equals(current)) {
                sessions.values().forEach(TorrentSession::requestRediscovery);
            }
            lastNetworkAddresses = current;
        } catch (RuntimeException unavailable) {
            logger.warn("Network change check unavailable. Periodic peer discovery continues.");
        }
    }

    /**
     * Whether the torrent is waiting for a free slot.
     *
     * @param hash info hash (hex)
     * @return true if queued
     */
    public boolean isQueued(String hash) {
        return queue.isQueued(hash);
    }

    /**
     * The torrents in queue priority order.
     *
     * @return info hashes, highest priority first
     */
    public List<String> queueOrder() {
        return queue.order();
    }

    /**
     * Move a torrent in the queue.
     *
     * @param hash info hash
     * @param move one of top, up, down, bottom
     * @throws IllegalArgumentException for an unknown torrent or move
     */
    public void moveInQueue(String hash, String move) {
        if (!sessions.containsKey(hash)) {
            throw new IllegalArgumentException("Torrent not found: " + hash);
        }
        switch (move) {
            case "top" -> queue.moveToTop(hash);
            case "up" -> queue.moveUp(hash);
            case "down" -> queue.moveDown(hash);
            case "bottom" -> queue.moveToBottom(hash);
            default -> throw new IllegalArgumentException("Unknown move \"" + move + "\"; use top, up, down or bottom");
        }
    }

    /** Re-apply the queue limits now (after a setting changed). */
    public void applyQueueLimits() {
        queue.process();
    }

    private void startNow(String hash, TorrentSession session, TorrentQueueManager.Queueable registration) {
        session.clearStorageErrorForRetry();
        ensureListener();
        if (allowsLocalDiscovery(session)) {
            announceLocally(hash, session);
        }
        executor.submit(() -> {
            if (!queue.hasSlot(hash, registration)) {
                return; // paused, removed or shut down while this start was waiting for a thread
            }
            try {
                session.startQueued(queue, hash, registration);
            } catch (Exception e) {
                logger.error("Torrent %s stopped with an error: %s", hash, e.getMessage());
            }
        });
    }

    public String addTorrent(String input, String outputDir) throws Exception {
        String hash = addTorrent(input, outputDir, session -> { });
        boolean magnet = input.startsWith("magnet:");
        remember(hash, new com.example.jtorrent.persistence.DownloadList.Entry(magnet ? "magnet" : "file",
                magnet ? input : Paths.get(input).toAbsolutePath().toString(),
                Paths.get(outputDir).toAbsolutePath().toString()));
        return hash;
    }

    /**
     * Add a torrent, letting the caller set up its session before anything can start it.
     *
     * @param input path of a .torrent file or a magnet link
     * @param outputDir where the files are saved
     * @param setup called with the new session before it is registered
     * @return the info hash (hex)
     * @throws Exception if the input is invalid or the torrent is already in the list
     */
    public String addTorrent(String input, String outputDir, java.util.function.Consumer<TorrentSession> setup)
            throws Exception {
        URI uri = input.startsWith("magnet:") ? URI.create(input) : Paths.get(input).toUri();
        Path output = Paths.get(outputDir);

        TorrentSession session = new TorrentSession(uri, output, config, Logger.getLogger("TorrentSession"));
        session.usePayloadClaim(payloads.new Claim());
        session.useSharedLimits(bandwidthLimiter, connectionManager);
        session.useIdentitySource(this::identity);
        session.useUdpPortSource(this::udpPort);
        setup.accept(session);

        var parsed = session.magnet() == null
                ? com.example.jtorrent.parser.TorrentFile.parse(Paths.get(input).toFile()) : null;
        String hash = parsed != null ? parsed.infoHashHex() : session.magnet().getInfoHashHex();

        if (parsed == null) {
            session.onPrivateMagnet(() -> {
                var list = downloadList;
                if (list != null) {
                    list.restrictMagnet(hash);
                }
            });
        }
        if (parsed != null) {
            session.useRegisteredTorrent(parsed);
        }
        TorrentQueueManager.Queueable registration = new TorrentQueueManager.Queueable() {
            @Override
            public boolean isRunning() {
                return session.isRunning();
            }

            @Override
            public boolean isComplete() {
                return session.isComplete();
            }

            @Override
            public boolean hasFailed() {
                return session.getSessionError() != null;
            }

            @Override
            public void start() {
                startNow(hash, session, this);
            }

            @Override
            public void stop() {
                session.stop();
            }
        };
        synchronized (queue) {
            if (closed) {
                throw new IllegalStateException("Torrent manager is shut down");
            }
            if (sessions.putIfAbsent(hash, session) != null) {
                throw new IllegalStateException("Torrent already exists: " + hash);
            }
            queue.add(hash, registration);
        }
        byte[] infoHashBytes = hexToBytes(hash);
        String name = session.getName() != null ? session.getName() : (parsed != null ? parsed.name() : hash);
        long size = parsed != null ? parsed.totalLength()
                : session.getTorrentFile() != null ? session.getTorrentFile().totalLength() : 0;
        eventBus.publish(new TorrentAddedEvent(infoHashBytes, name, size));
        logger.info("Added torrent: %s", hash);

        return hash;
    }

    /**
     * Keep the list of added downloads on disk from now on, so {@link #restoreDownloads()} can bring them back.
     *
     * @param list where to keep them
     */
    public void setDownloadList(com.example.jtorrent.persistence.DownloadList list) {
        this.downloadList = list;
    }

    /**
     * Remember a download in the saved list (if there is one).
     *
     * @param hash info hash
     * @param entry what it was added from
     */
    public void remember(String hash, com.example.jtorrent.persistence.DownloadList.Entry entry) {
        com.example.jtorrent.persistence.DownloadList list = downloadList;
        if (list != null) {
            list.put(hash, entry);
        }
    }

    /**
     * Add again, and start if the settings say new downloads start by themselves, every download in the saved list.
     * One that cannot be added (its .torrent is gone) is dropped from the list.
     *
     * @return how many were restored
     */
    public int restoreDownloads() {
        com.example.jtorrent.persistence.DownloadList list = downloadList;
        if (list == null) {
            return 0;
        }
        int restored = 0;
        List<String> toStart = new java.util.ArrayList<>();
        List<TorrentSession> saved = new java.util.ArrayList<>();
        for (var item : list.load().entrySet()) {
            String hash = item.getKey();
            var entry = item.getValue();
            try {
                if (!entry.kind().equals("link") && !entry.kind().equals("magnet")
                        && !Files.isRegularFile(Paths.get(entry.input()))) {
                    logger.warn("Not restoring %s: %s is gone", hash, entry.input());
                    list.remove(hash);
                    continue;
                }
                boolean chooseFiles = (entry.kind().equals("link") || entry.chooseFiles())
                        && !Files.exists(Paths.get(config.getStateDirectory(), hash + ".state"));
                if (entry.kind().equals("link")) {
                    new com.example.jtorrent.share.ShareReceiver(this).add(entry.input(), Paths.get(entry.outputDir()),
                            chooseFiles);
                } else {
                    addTorrent(entry.input(), entry.outputDir(), session -> {
                        session.holdForFileSelection(chooseFiles);
                        if (entry.privateMagnet()) {
                            session.restrictMagnetDiscovery();
                        }
                    });
                }
                restored++;
                TorrentSession session = sessions.get(hash);
                if (session != null) {
                    saved.add(session);
                }
                if (config.isAutoStart() && !entry.paused()) {
                    toStart.add(hash);
                }
            } catch (Exception e) {
                logger.warn("Could not restore %s: %s", hash, e.getMessage());
            }
        }
        reserveSavedPayloads(saved);
        for (String hash : toStart) {
            try {
                queue.request(hash);
            } catch (RuntimeException e) {
                logger.warn("Could not start %s: %s", hash, e.getMessage());
            }
        }
        return restored;
    }

    PayloadReservations payloads() {
        return payloads;
    }

    /** Before anything starts, paused torrents get their files back. The one with the most verified data goes first. */
    private void reserveSavedPayloads(List<TorrentSession> restored) {
        record Saved(TorrentSession session, int pieces) {
        }
        restored.stream().map(session -> new Saved(session, session.savedPieces()))
                .filter(item -> item.pieces() >= 0)
                .sorted(java.util.Comparator.comparingInt(Saved::pieces).reversed())
                .forEach(item -> {
                    try {
                        item.session().reserveSavedPayload();
                    } catch (IOException | RuntimeException e) {
                        // Starting this torrent shows the same reason in the list
                        logger.warn("Files of a restored torrent are not reserved: %s", e.getMessage());
                    }
                });
    }

    /**
     * Something to do when a download is taken out, before its files may be deleted.
     *
     * @param listener gets the info hash
     */
    public void onRemoved(java.util.function.Consumer<String> listener) {
        removalListeners.add(listener);
    }

    public void removeTorrent(String hash) throws Exception {
        synchronized (queue) {
            TorrentSession removed = sessions.remove(hash);
            if (removed == null) {
                throw new IllegalArgumentException("Torrent not found: " + hash);
            }
            queue.remove(hash);
            removed.retirePayloadClaim();
        }
        com.example.jtorrent.persistence.DownloadList list = downloadList;
        if (list != null) {
            list.remove(hash);
        }
        removalListeners.forEach(listener -> listener.accept(hash));
        byte[] infoHashBytes = hexToBytes(hash);
        eventBus.publish(new TorrentRemovedEvent(infoHashBytes, false));
        logger.info("Removed torrent: %s", hash);
    }

    public void startTorrent(String hash) throws Exception {
        TorrentSession session = sessions.get(hash);
        if (session == null) {
            throw new IllegalArgumentException("Torrent not found: " + hash);
        }

        commands.lock();
        try {
            rememberPause(List.of(hash), false);
            queue.request(hash);
        } finally {
            commands.unlock();
        }
    }

    private void rememberPause(Collection<String> hashes, boolean paused) {
        var list = downloadList;
        if (list != null) {
            list.setPaused(hashes, paused);
        }
    }

    /** A peer sent too many corrupt pieces: ban its address for every torrent and drop its connections. */
    private void banEverywhere(java.net.InetAddress address) {
        banAddress(address);
    }

    public void stopTorrent(String hash) throws Exception {
        TorrentSession session = sessions.get(hash);
        if (session == null) {
            throw new IllegalArgumentException("Torrent not found: " + hash);
        }
        commands.lock();
        try {
            queue.release(hash);
            session.stop();
            rememberPause(List.of(hash), true);
        } finally {
            commands.unlock();
        }
    }

    /**
     * Stop every torrent that is running (they stay in the list and can be resumed).
     *
     * @return how many were stopped
     */
    public int pauseAll() {
        commands.lock();
        try {
            int stopped = queue.releaseAll();
            rememberPause(sessions.keySet(), true);
            return stopped;
        } finally {
            commands.unlock();
        }
    }

    /**
     * Start every torrent that is not running.
     *
     * @return how many were started
     */
    public int resumeAll() {
        commands.lock();
        try {
            rememberPause(sessions.keySet(), false);
            int resumed = 0;
            for (Map.Entry<String, TorrentSession> entry : sessions.entrySet()) {
                if (!entry.getValue().isRunning() && !queue.isQueued(entry.getKey())) {
                    try {
                        queue.request(entry.getKey());
                        resumed++;
                    } catch (Exception e) {
                        logger.error("Failed to resume torrent %s: %s", entry.getKey(), e.getMessage());
                    }
                }
            }
            return resumed;
        } finally {
            commands.unlock();
        }
    }

    /**
     * Info hash under which a session is registered.
     *
     * @param session session
     * @return hash (hex), or null if the manager does not own it
     */
    public String hashOf(TorrentSession session) {
        if (session == null) {
            return null;
        }
        var file = session.getTorrentFile();
        String hash = file != null ? file.infoHashHex()
                : session.magnet() == null ? null : session.magnet().getInfoHashHex();
        return hash != null && sessions.get(hash) == session ? hash : null;
    }

    /**
     * Peer actions for one torrent's peer list: disconnecting acts on that torrent only, banning an IP acts on every
     * torrent (and on the shared, saved ban list).
     *
     * @param session the torrent whose peers are shown
     * @return control
     */
    public PeerControl peerControl(TorrentSession session) {
        return new PeerControl() {
            @Override
            public boolean disconnectPeer(java.net.InetSocketAddress address) {
                return session.disconnectPeer(address);
            }

            @Override
            public int banPeer(String ip) {
                return TorrentSessionManager.this.banPeer(ip);
            }
        };
    }

    /**
     * The torrent file of a torrent, also before it has been started (a torrent added from a file is read when it is
     * added).
     *
     * @param hash info hash in hex
     * @return the torrent, or null for a magnet link whose metadata is not here yet
     */
    public com.example.jtorrent.parser.TorrentFile torrentFileOf(String hash) {
        TorrentSession session = sessions.get(hash);
        return session == null ? null : session.getTorrentFile();
    }

    public TorrentSession getSession(String hash) {
        return sessions.get(hash);
    }

    public Collection<TorrentSession> getAllSessions() {
        return sessions.values();
    }

    /**
     * The configuration this manager and its sessions run with.
     *
     * @return config
     */
    public Config getConfig() {
        return config;
    }

    /**
     * The TCP port the shared listener is bound to.
     *
     * @return port, or -1 while no torrent has been started
     */
    public synchronized int getListenPort() {
        return listener == null ? -1 : listener.getPort();
    }

    /** Open the one listener for every torrent if it is not open yet. */
    private com.example.jtorrent.network.PortMappingService.Endpoints mappingEndpoints =
            com.example.jtorrent.network.PortMappingService.Endpoints.system();
    private PeriodicRunner mappingRunner = PeriodicRunner.system();

    /**
     * Where the router is and how renewals are scheduled (the real network by default; tests use fakes). Call before
     * the first torrent starts.
     *
     * @param endpoints gateway addresses
     * @param runner schedules the renewals
     */
    public synchronized void usePortMapping(com.example.jtorrent.network.PortMappingService.Endpoints endpoints,
            PeriodicRunner runner) {
        this.mappingEndpoints = endpoints;
        this.mappingRunner = runner;
    }

    private final java.util.concurrent.ExecutorService mappingExecutor = java.util.concurrent.Executors
            .newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "Port-Mapping");
                thread.setDaemon(true);
                return thread;
            });
    // touched only on the mapping thread
    private volatile com.example.jtorrent.network.PortMappingService portMapping;
    private List<com.example.jtorrent.network.PortMappingService.Mapping> mappedPorts = List.of();

    /** The ports that should be open on the router now: the listen port and the DHT port, when UPnP is enabled. */
    private List<com.example.jtorrent.network.PortMappingService.Mapping> wantedMappings() {
        if (!config.isUpnpEnabled() || listener == null || listener.localAddress().isLoopbackAddress()) {
            return List.of();
        }
        List<com.example.jtorrent.network.PortMappingService.Mapping> wanted = new java.util.ArrayList<>();
        wanted.add(new com.example.jtorrent.network.PortMappingService.Mapping(listener.getPort(),
                com.example.jtorrent.network.PortMappingService.Protocol.TCP));
        if (config.isDhtEnabled() && config.getDhtPort() > 0) {
            wanted.add(new com.example.jtorrent.network.PortMappingService.Mapping(config.getDhtPort(),
                    com.example.jtorrent.network.PortMappingService.Protocol.UDP));
        }
        return wanted;
    }

    /** Bring the router's mappings in line with the configuration, in the background (discovery can take seconds). */
    private synchronized void refreshPortMapping() {
        List<com.example.jtorrent.network.PortMappingService.Mapping> wanted = wantedMappings();
        com.example.jtorrent.network.PortMappingService.Endpoints endpoints = mappingEndpoints;
        PeriodicRunner runner = mappingRunner;
        try {
            mappingExecutor.submit(() -> applyMappings(wanted, endpoints, runner));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // shutting down
        }
    }

    private void applyMappings(List<com.example.jtorrent.network.PortMappingService.Mapping> wanted,
            com.example.jtorrent.network.PortMappingService.Endpoints endpoints, PeriodicRunner runner) {
        if (wanted.equals(mappedPorts)) {
            return;
        }
        if (portMapping != null) {
            portMapping.close();
            portMapping = null;
            mappedPorts = List.of();
        }
        if (wanted.isEmpty()) {
            return;
        }
        com.example.jtorrent.network.PortMappingService service = new com.example.jtorrent.network.PortMappingService(
                endpoints, runner, java.time.Duration.ofHours(1));
        com.example.jtorrent.network.PortMappingService.MappingResult result = service.start(wanted);
        if (result.success()) {
            portMapping = service;
            mappedPorts = wanted;
        } else {
            logger.warn("Could not open the ports on the router: %s", result.error());
            service.close();
        }
    }

    /**
     * How a port was opened on the router.
     *
     * @return {@code UPNP}, {@code NAT_PMP} or {@code PCP}, or empty when no mapping is active
     */
    public java.util.Optional<String> portMappingMethod() {
        com.example.jtorrent.network.PortMappingService service = portMapping;
        return service == null ? java.util.Optional.empty() : service.getActiveMethod().map(Enum::name);
    }

    /**
     * The router's outside address as it reported it while opening a port.
     *
     * @return the address, or empty
     */
    public java.util.Optional<java.net.InetAddress> portMappingExternalAddress() {
        com.example.jtorrent.network.PortMappingService service = portMapping;
        return service == null ? java.util.Optional.empty() : service.getExternalAddress();
    }

    /** Open the port for incoming peers now instead of when the first torrent starts. */
    public synchronized void startListening() {
        ensureListener();
    }

    /**
     * Whether the listener for incoming peers is open.
     *
     * @return true when peers can connect
     */
    public synchronized boolean isListening() {
        return listener != null;
    }

    /**
     * Whether the queue is being processed (it stops when the manager is shut down).
     *
     * @return true while the queue ticker runs
     */
    public boolean isQueueRunning() {
        return !queueTicker.isShutdown();
    }

    private com.example.jtorrent.identity.NodeIdentity identity;
    private final Object identityLock = new Object();
    private volatile com.example.jtorrent.utp.UdpPort udpPort;
    private volatile java.util.function.Predicate<java.net.Socket> inboundTaker;
    private volatile java.util.function.Function<com.example.jtorrent.share.ShareLink, com.example.jtorrent.share.SenderPaths> senderPathsFactory;

    /**
     * The UDP port that carries uTP (and the DHT when it runs on the same port number).
     *
     * @return the port, or null before the listener starts or with {@code transport = tcp}
     */
    public com.example.jtorrent.utp.UdpPort udpPort() {
        return udpPort;
    }

    /**
     * Use this node identity for encrypted connections instead of the one in the state directory.
     *
     * @param identity the identity
     */
    public void useIdentity(com.example.jtorrent.identity.NodeIdentity identity) {
        synchronized (identityLock) {
            this.identity = identity;
        }
    }

    /**
     * This node's identity: the NodeId links name, and the key of its encrypted connections.
     *
     * @return the identity, or null if it cannot be read
     */
    public com.example.jtorrent.identity.NodeIdentity identity() {
        synchronized (identityLock) {
            return loadIdentity();
        }
    }

    private com.example.jtorrent.identity.NodeIdentity loadIdentity() {
        if (identity == null) {
            try {
                identity = new com.example.jtorrent.identity.IdentityStore(Paths.get(config.getStateDirectory()))
                        .loadOrCreate();
            } catch (java.io.IOException e) {
                logger.error("The node identity could not be read: %s", e.getMessage());
            }
        }
        return identity;
    }

    /**
     * Use these transports for local network discovery instead of the multicast groups (tests use a loopback network).
     * Call before the first torrent starts.
     *
     * @param transports the transports
     */
    public synchronized void useLocalDiscovery(List<com.example.jtorrent.discovery.LsdTransport> transports) {
        this.lsdTransports = List.copyOf(transports);
    }

    private List<com.example.jtorrent.discovery.LsdTransport> lsdTransports;
    private com.example.jtorrent.discovery.LocalServiceDiscovery localDiscovery;

    /** Start local network discovery with the listener, when it is switched on. */
    private void startLocalDiscovery() {
        if (localDiscovery != null || listener == null || !config.isLsdEnabled()) {
            return;
        }
        List<com.example.jtorrent.discovery.LsdTransport> transports = lsdTransports;
        if (transports == null) {
            // Peers on the LAN cannot reach a loopback listener. Never publish its hashes there.
            if (listener.localAddress().isLoopbackAddress()) {
                return;
            }
            transports = new java.util.ArrayList<>();
            try {
                transports.add(com.example.jtorrent.discovery.MulticastLsdTransport.ipv4());
            } catch (java.io.IOException e) {
                logger.info("Local network discovery over IPv4 is not available: %s", e.getMessage());
            }
            try {
                transports.add(com.example.jtorrent.discovery.MulticastLsdTransport.ipv6());
            } catch (java.io.IOException e) {
                logger.info("Local network discovery over IPv6 is not available: %s", e.getMessage());
            }
        }
        if (transports.isEmpty()) {
            return;
        }
        localDiscovery = new com.example.jtorrent.discovery.LocalServiceDiscovery(transports, this::getListenPort,
                this::announcedInfoHashes, (hash, peer) -> {
                    TorrentSession session = runningSessionFor(hash);
                    if (session != null && allowsLocalDiscovery(session)) {
                        session.addLocalPeer(peer);
                    }
                }, System::currentTimeMillis, PeriodicRunner.system(), new java.security.SecureRandom());
        localDiscovery.start();
    }

    synchronized boolean localDiscoveryRunning() {
        return localDiscovery != null;
    }

    private boolean allowsLocalDiscovery(TorrentSession session) {
        return config.isLsdEnabled() && session.allowsPublicDiscovery();
    }

    /** Tell the local network at once that this torrent is here, and hand the session peers already heard. */
    private void announceLocally(String hash, TorrentSession session) {
        com.example.jtorrent.discovery.LocalServiceDiscovery discovery;
        synchronized (this) {
            discovery = localDiscovery;
        }
        if (discovery != null) {
            byte[] infoHash = hexToBytes(hash);
            Thread.ofVirtual().name("lsd-announce").start(() -> {
                if (sessions.get(hash) == session && allowsLocalDiscovery(session)) {
                    discovery.announce(infoHash);
                }
            });
        }
    }

    /**
     * Let something look at each incoming uTP connection first (a hole punch waiting for the other node takes its
     * connection; every other one is served as usual).
     *
     * @param taker returns true when it took the connection
     */
    /**
     * How the sender of a share link is reached other than at its addresses (through a relay, by a punched connection);
     * set by the application that has the identity, the relays and the DHT.
     *
     * @param factory gives the paths for a link, or null for none
     */
    public void setSenderPathsFactory(
            java.util.function.Function<com.example.jtorrent.share.ShareLink, com.example.jtorrent.share.SenderPaths> factory) {
        this.senderPathsFactory = factory;
    }

    /**
     * The paths to the sender of a link.
     *
     * @param link the share link
     * @return the paths, or null when none can be opened from here
     */
    public com.example.jtorrent.share.SenderPaths senderPathsFor(com.example.jtorrent.share.ShareLink link) {
        java.util.function.Function<com.example.jtorrent.share.ShareLink, com.example.jtorrent.share.SenderPaths> factory =
                senderPathsFactory;
        return factory == null ? null : factory.apply(link);
    }

    public void takeInboundFirst(java.util.function.Predicate<java.net.Socket> taker) {
        this.inboundTaker = taker;
    }

    /**
     * Serve a connection that was made some other way (a hole punch, a relay session) as an incoming peer.
     *
     * @param socket the connected socket; it is closed if nothing is listening
     */
    public void serveInbound(java.net.Socket socket) {
        InboundListener current;
        synchronized (this) {
            ensureListener();
            current = listener;
        }
        if (current != null) {
            current.serveAccepted(socket);
        } else {
            try {
                socket.close();
            } catch (java.io.IOException ignored) {
                // closing anyway
            }
        }
    }

    private synchronized void ensureListener() {
        if (closed) {
            return;
        }
        listenerRequested = true;
        if (listener != null) {
            return;
        }
        int port = config.getPort() > 0 ? config.getPort() : 6881;
        try {
            listener = new InboundListener(InboundListener.bindAddress(config.getListenAddress()), port,
                    address -> getBanlist().isBanned(address), this::runningSessionFor,
                    connectionManager, config::getEncryption, this::servedInfoHashes, this::identity);
        } catch (java.io.IOException e) {
            logger.error("Could not listen for incoming peers on port %d: %s", port, e.getMessage());
        }
        if (listener != null && udpPort == null && !"tcp".equals(config.getTransport())) {
            try {
                com.example.jtorrent.utp.UdpPort bound = com.example.jtorrent.utp.UdpPort.bind(
                        new java.net.InetSocketAddress(listener.localAddress(), port));
                InboundListener current = listener;
                bound.utp().onAccept(socket -> {
                    java.util.function.Predicate<java.net.Socket> taker = inboundTaker;
                    if (taker == null || !taker.test(socket)) {
                        current.serveAccepted(socket);
                    }
                });
                udpPort = bound;
            } catch (java.net.SocketException e) {
                logger.warn("uTP is off: UDP port %d could not be bound: %s", port, e.getMessage());
            }
        }
        startLocalDiscovery();
        refreshPortMapping();
    }

    /** What is told to the local network: only torrents eligible for local discovery. */
    private java.util.Collection<byte[]> announcedInfoHashes() {
        java.util.List<byte[]> hashes = new java.util.ArrayList<>();
        for (Map.Entry<String, TorrentSession> entry : sessions.entrySet()) {
            if (entry.getValue().isRunning() && allowsLocalDiscovery(entry.getValue())) {
                hashes.add(hexToBytes(entry.getKey()));
            }
        }
        return hashes;
    }

    private java.util.Collection<byte[]> servedInfoHashes() {
        java.util.List<byte[]> hashes = new java.util.ArrayList<>();
        for (Map.Entry<String, TorrentSession> entry : sessions.entrySet()) {
            if (entry.getValue().isRunning()) {
                hashes.add(hexToBytes(entry.getKey()));
            }
        }
        return hashes;
    }

    private TorrentSession runningSessionFor(byte[] infoHash) {
        return sessions.get(java.util.HexFormat.of().formatHex(infoHash));
    }

    /** Re-evaluate both address and port. Never retain a broader listener after a failed change. */
    public synchronized void rebindListener() {
        if (!listenerRequested || closed) {
            return;
        }
        int port = config.getPort() > 0 ? config.getPort() : 6881;
        java.net.InetAddress wanted = IPBanlistManager.literal(config.getListenAddress());
        boolean changed = listener != null && (listener.getPort() != port || wanted == null
                || !(listener.localAddress().equals(wanted)
                    || listener.localAddress().isAnyLocalAddress() && wanted.isAnyLocalAddress()));
        if (localDiscovery != null && lsdTransports == null && (changed || !config.isLsdEnabled())) {
            localDiscovery.close();
            localDiscovery = null;
        }
        if (changed) {
            listener.close();
            listener = null;
            if (udpPort != null) {
                udpPort.close();
                udpPort = null;
            }
        }
        if (listener == null) {
            ensureListener();
        } else {
            startLocalDiscovery();
        }
    }

    public String getDownloadDirectory() {
        return config.getDownloadDirectory();
    }

    /**
     * The limiter shared by every torrent.
     *
     * @return limiter
     */
    public BandwidthLimiter getBandwidthLimiter() {
        return bandwidthLimiter;
    }

    /**
     * The connection budget shared by every torrent.
     *
     * @return connection manager
     */
    public PeerConnectionManager getConnectionManager() {
        return connectionManager;
    }

    /**
     * Change the global speed caps while torrents run; also stored in the config.
     *
     * @param uploadBytesPerSec   upload cap, 0 = unlimited
     * @param downloadBytesPerSec download cap, 0 = unlimited
     */
    public void setSpeedLimits(long uploadBytesPerSec, long downloadBytesPerSec) {
        config.setMaxUploadBytesPerSec(uploadBytesPerSec);
        config.setMaxDownloadBytesPerSec(downloadBytesPerSec);
        bandwidthLimiter.setGlobalUploadLimit(uploadBytesPerSec);
        bandwidthLimiter.setGlobalDownloadLimit(downloadBytesPerSec);
    }

    /**
     * Apply the limits of the configuration to everything that is running: the speed caps and the connection limits of the
     * torrents already started (new torrents read the configuration themselves).
     */
    public void applyConfigLimits() {
        setSpeedLimits(config.getMaxUploadBytesPerSec(), config.getMaxDownloadBytesPerSec());
        connectionManager.setMaxGlobalPeers(config.getMaxGlobalPeers());
        rebindListener();
        refreshPortMapping();
        // the DHT node may take a while to bootstrap: do not hold up the caller (the settings dialog)
        List<TorrentSession> running = new java.util.ArrayList<>(sessions.values());
        Thread dht = new Thread(() -> running.forEach(TorrentSession::applyDhtSettings), "Dht-Settings");
        dht.setDaemon(true);
        dht.start();
        for (TorrentSession session : sessions.values()) {
            if (session.getTorrentFile() != null) {
                connectionManager.setMaxPeersPerTorrent(session.getTorrentFile().infoHashHex(), config.getMaxPeers());
            }
        }
    }

    /**
     * Cap one torrent in addition to the global caps.
     *
     * @param hash                info hash (hex)
     * @param uploadBytesPerSec   upload cap, 0 = unlimited
     * @param downloadBytesPerSec download cap, 0 = unlimited
     */
    public void setTorrentSpeedLimits(String hash, long uploadBytesPerSec, long downloadBytesPerSec) {
        bandwidthLimiter.setTorrentLimits(hash, uploadBytesPerSec, downloadBytesPerSec);
    }

    /**
     * Ban an address for every torrent: it is added to the shared (saved) ban list and closed on every session.
     *
     * @param ip IPv4 or IPv6 literal
     * @return number of connections closed
     */
    public int banPeer(String ip) {
        java.net.InetAddress address = IPBanlistManager.literal(ip);
        return address == null ? 0 : banAddress(address).closed();
    }

    public record BanResult(int closed, boolean saved) {
    }

    /** Persist once per shared ban list, even if the address is connected to several torrents. */
    public BanResult banAddress(java.net.InetAddress address) {
        boolean saved = getBanlist().banAndSave(address.getHostAddress());
        int closed = 0;
        for (TorrentSession session : sessions.values()) {
            closed += session.disconnectAddress(address);
        }
        return new BanResult(closed, saved);
    }

    /**
     * Import a blocklist (P2P plaintext, eMule .dat, CIDR, ranges); its path is kept in the settings and reloaded at
     * the next start.
     *
     * @param file blocklist file
     * @return number of entries loaded
     */
    public int importBlocklist(java.io.File file) {
        int entries = getBanlist().loadBlocklist(file);
        if (entries > 0) {
            config.setBlocklistPath(file.getAbsolutePath());
        }
        return entries;
    }

    /**
     * The ban list shared by all torrents (saved in the state directory).
     *
     * @return ban list
     */
    public IPBanlistManager getBanlist() {
        return IPBanlistManager.forConfig(config);
    }

    public void shutdown() {
        queueTicker.shutdownNow();
        synchronized (queue) {
            if (closed) {
                return;
            }
            closed = true;
            queue.shutdown();
            sessions.clear();
        }
        synchronized (this) {
            if (listener != null) {
                listener.close();
                listener = null;
            }
            if (udpPort != null) {
                udpPort.close();
                udpPort = null;
            }
            if (localDiscovery != null) {
                localDiscovery.close();
                localDiscovery = null;
            }
        }
        // The sessions released only their own entries. This manager owns the global cleanup thread.
        connectionManager.shutdown();
        try {
            mappingExecutor.submit(() -> applyMappings(List.of(), mappingEndpoints, mappingRunner)).get(15,
                    java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            logger.warn("Could not delete the router mappings: %s", e.getMessage());
        }
        mappingExecutor.shutdown();
        executor.shutdown();
        try {
            // a session that was still starting must be done creating files before the caller deletes the folder
            if (!executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)) {
                logger.warn("Sessions were still stopping after 15 seconds");
            } else {
                payloads.releaseAll();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return data;
    }
}
