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
public class HeadlessServer {

    private static final Logger logger = Logger.getLogger(HeadlessServer.class);

    private final Config config;
    private final AppServices services;
    private final TorrentSessionManager sessionManager;
    private final WebServer webServer;
    private volatile boolean running = false;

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
        AuthManager authManager = new AuthManager(config.getWebPassword());

        this.webServer = new WebServer(config, router, authManager, sessionManager::getAllSessions);
        this.webServer.setHealth(this::subsystems);
    }

    public void start() throws Exception {
        if (running) {
            return;
        }

        running = true;
        LoggingSettings.apply(config);
        StreamingManager streaming = services.streaming();
        webServer.setStreamEndpoint(new StreamEndpoint(streaming, sessionManager::getSession));
        sessionManager.startListening();
        webServer.start();

        logger.info("Headless server started");
        logger.info("REST API: http://localhost:%d/api", config.getWebPort());
        logger.info("WebSocket: ws://localhost:%d", config.getWebSocketPort());
        logger.info("Media streams: http://127.0.0.1:%d/stream/{infoHash}/{fileIndex}", streaming.getPort());

        Runtime.getRuntime().addShutdownHook(new Thread(this::stop));

        while (running) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    public void stop() {
        if (!running) {
            return;
        }

        running = false;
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

        new HeadlessServer(config, store).start();
    }
}
