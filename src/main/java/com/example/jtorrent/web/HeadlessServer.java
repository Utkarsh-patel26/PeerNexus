package com.example.jtorrent.web;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.logging.LoggingSettings;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.streaming.StreamingManager;

/**
 * The application without a window: the same {@link AppServices} as the desktop application, plus the REST API, the
 * WebSocket stream and the media stream server.
 */
public final class HeadlessServer {

    private static final Logger logger = Logger.getLogger(HeadlessServer.class);

    private final Config config;
    private final AppServices services;
    private final TorrentSessionManager sessionManager;
    private final WebServer webServer;
    private volatile boolean running = false;
    private boolean openBrowser;
    private com.example.jtorrent.cli.InstanceHandoff handoff;
    private java.util.concurrent.ScheduledExecutorService idleHeapTimer;

    /** Gives the memory of a finished transfer back (see {@link com.example.jtorrent.util.IdleHeap}). */
    private void startIdleHeap() {
        com.example.jtorrent.util.IdleHeap idleHeap = new com.example.jtorrent.util.IdleHeap(System::nanoTime, System::gc);
        com.example.jtorrent.events.EventBus.getInstance().subscribe(com.example.jtorrent.events.TransferStatsEvent.class,
                event -> idleHeap.rate(event.getDownloadRate() + event.getUploadRate()));
        idleHeapTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "idle-heap");
            thread.setDaemon(true);
            return thread;
        });
        idleHeapTimer.scheduleWithFixedDelay(idleHeap::tick, 5, 5, java.util.concurrent.TimeUnit.SECONDS);
    }

    public HeadlessServer(Config config) {
        this(config, new ConfigStore(ConfigStore.DEFAULT_FILE));
    }

    /**
     * Create a server whose settings changes made over REST are saved to the given store.
     *
     * @param config settings in use
     * @param store where changed settings are saved
     */
    public HeadlessServer(Config config, ConfigStore store) {
        this(config, store, null, null);
    }

    /**
     * Create a server that also serves the browser interface and may listen on one address only.
     *
     * @param config settings in use
     * @param store where changed settings are saved
     * @param uiDirectory folder of the built interface, null to serve the API only
     * @param bindAddress address to listen on, null for every address
     */
    public HeadlessServer(Config config, ConfigStore store, java.nio.file.Path uiDirectory, String bindAddress) {
        this(config, store, uiDirectory, bindAddress, defaultAuth(config));
    }

    private static AuthManager defaultAuth(Config config) {
        if (config.getWebPassword() == null && !config.getWebPasswordHash().isEmpty()) {
            return AuthManager.withHash(config.getWebPasswordHash());
        }
        return new AuthManager(config.getWebPassword());
    }

    /**
     * Create a server with the given authenticator.
     *
     * @param config settings in use
     * @param store where changed settings are saved
     * @param uiDirectory folder of the built interface, null to serve the API only
     * @param bindAddress address to listen on, null for every address
     * @param authManager what decides who may use the API
     */
    public HeadlessServer(Config config, ConfigStore store, java.nio.file.Path uiDirectory, String bindAddress,
            AuthManager authManager) {
        this.config = config;
        this.services = AppServices.create(store, config);
        this.sessionManager = services.sessions();

        TorrentController torrentController = new TorrentController(sessionManager);
        PeerController peerController = new PeerController(sessionManager);
        StatsController statsController = new StatsController(sessionManager);

        RestRouter router = new RestRouter(torrentController, peerController, statsController,
                new SettingsController(sessionManager, store));
        router.setObservability(new ObservabilityController(sessionManager, config,
                com.example.jtorrent.logging.PerformanceMetrics.shared()));
        router.setManagement(new ManagementController(services));
        router.setShares(new ShareController(services));
        router.setPlayer(new PlayerController(services.player()));
        router.setRooms(new RoomController(services));

        this.webServer = new WebServer(config, router, authManager, sessionManager::getAllSessions);
        this.webServer.setHealth(this::subsystems);
        this.webServer.setMovies(services.movies());
        if (bindAddress != null) {
            this.webServer.setBindAddress(bindAddress);
        }
        if (uiDirectory != null) {
            this.webServer.setUiDirectory(uiDirectory);
        }
    }

    public void start() throws Exception {
        if (running) {
            return;
        }
        webServer.requirePasswordIfReachable();

        running = true;
        LoggingSettings.apply(config);
        StreamingManager streaming = services.streaming();
        webServer.setStreamEndpoint(new StreamEndpoint(streaming, sessionManager::getSession));
        sessionManager.startListening();
        webServer.start();
        startIdleHeap();

        logger.info("Headless server started");
        logger.info("REST API: http://localhost:%d/api", config.getWebPort());
        logger.info("WebSocket: ws://localhost:%d", config.getWebSocketPort());
        logger.info("Media streams: http://127.0.0.1:%d/stream/{infoHash}/{fileIndex}", streaming.getPort());

        listenForLinks();
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop));
        if (openBrowser) {
            openInBrowser("http://localhost:" + webServer.getPort() + "/");
        }

        while (running) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    /**
     * Take the links that the system hands over (a clicked {@code peernexus://} or magnet link): to the page when one is
     * open, otherwise by opening the page on the prompt that shows what the link is.
     */
    private void listenForLinks() {
        java.util.function.Consumer<String> onLink = link -> {
            if (webServer.getStatsPublisher().clientCount() > 0) {
                webServer.getStatsPublisher().announceLink(link);
            } else if (openBrowser) {
                openInBrowser("http://localhost:" + webServer.getPort() + "/#/incoming?link="
                        + java.net.URLEncoder.encode(link, java.nio.charset.StandardCharsets.UTF_8));
            } else {
                logger.info("A link was opened but no page is open to show it: %s", link.length() > 60 ? link.substring(0, 60) + "..." : link);
            }
        };
        try {
            handoff = com.example.jtorrent.cli.InstanceHandoff.listen(
                    java.nio.file.Path.of(config.getStateDirectory()), onLink);
        } catch (java.io.IOException e) {
            logger.warn("Links opened while this runs will start a command-line download instead: %s", e.getMessage());
        }
        com.example.jtorrent.platform.MacOpenUri.install(onLink);
        Thread.ofVirtual().name("register-link-scheme").start(() -> {
            try {
                com.example.jtorrent.platform.UriSchemeRegistrar.registerThisInstallation();
            } catch (java.io.IOException e) {
                logger.debug("The link scheme was not registered: %s", e.getMessage());
            }
        });
    }

    /** Show the page in the default browser with the system's own opener; when that fails the address is in the log. */
    private static void openInBrowser(String address) {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String[] command = os.contains("win") ? new String[] {"rundll32", "url.dll,FileProtocolHandler", address}
                : os.contains("mac") ? new String[] {"open", address} : new String[] {"xdg-open", address};
        try {
            new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            logger.info("Opened %s in the browser", address);
        } catch (java.io.IOException | RuntimeException e) {
            logger.info("Open %s in a browser", address);
        }
    }

    public void stop() {
        if (!running) {
            return;
        }

        running = false;
        if (idleHeapTimer != null) {
            idleHeapTimer.shutdownNow();
        }
        if (handoff != null) {
            handoff.close();
        }
        webServer.stop();
        services.shutdown();
        logger.info("Headless server stopped");
    }

    /**
     * Every part of the server and whether it is running: the REST API, the WebSocket stream, the once-a-second
     * statistics ticker, the media stream server, the listener for incoming peers and the download queue.
     *
     * @return subsystem name to running
     */
    public java.util.Map<String, Boolean> subsystems() {
        java.util.Map<String, Boolean> state = new java.util.LinkedHashMap<>();
        state.put("rest", webServer.isRunning());
        state.put("websocket", webServer.getStatsPublisher().isRunning());
        state.put("statsTicker", webServer.isTickerRunning());
        state.put("streaming", services.isStreaming());
        state.put("peerListener", sessionManager.isListening());
        state.put("queue", sessionManager.isQueueRunning());
        return state;
    }

    public TorrentSessionManager getSessionManager() {
        return sessionManager;
    }

    public StreamingManager getStreamingManager() {
        try {
            return services.streaming();
        } catch (Exception e) {
            throw new IllegalStateException("The stream server cannot start: " + e.getMessage(), e);
        }
    }

    public AppServices getServices() {
        return services;
    }

    public WebServer getWebServer() {
        return webServer;
    }

    public static void main(String[] args) throws Exception {
        java.nio.file.Path configFile = com.example.jtorrent.cli.LaunchOptions.configFile(java.util.List.of(args));
        ConfigStore store = new ConfigStore(configFile);
        Config config = store.load();

        com.example.jtorrent.cli.LaunchOptions.apply(config, java.util.List.of(args));

        java.util.List<String> options = java.util.List.of(args);
        String named = LaunchOptionsValue.of(options, "--ui-dir");
        java.nio.file.Path ui = UiLocator.find(named == null ? null : java.nio.file.Paths.get(named), UiLocator.usualPlaces())
                .orElse(null);
        if (ui == null) {
            logger.info("No browser interface found (--ui-dir, or a ui folder next to the program): only the API is served");
        }
        WebCredentials.applyEnvironment(config, System::getenv);
        String bind = LaunchOptionsValue.of(options, "--bind");
        WebCredentials.Outcome credentials = WebCredentials.prepare(config, store, WebCredentials.reachableFromElsewhere(bind));
        if (credentials.generated() != null) {
            System.out.println();
            System.out.println("  First start: the web password was made for you. It is shown only this once;");
            System.out.println("  only a hash of it is kept. The user name is admin.");
            System.out.println();
            System.out.println("      " + credentials.generated());
            System.out.println();
            System.out.println("  To choose another: start once with --password <text> (used for that run only),");
            System.out.println("  or delete \"webPasswordHash\" from the settings file to get a new random one.");
            System.out.println();
        }
        HeadlessServer server = new HeadlessServer(config, store, ui, bind, credentials.auth());
        server.openBrowser = options.contains("--open") && ui != null;
        server.start();
    }
}
