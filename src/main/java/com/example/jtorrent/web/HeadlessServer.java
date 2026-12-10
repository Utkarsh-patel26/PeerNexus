package com.example.jtorrent.web;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.logging.LoggingSettings;
import com.example.jtorrent.core.TorrentSessionManager;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.streaming.StreamingManager;

public class HeadlessServer {

    private static final Logger logger = Logger.getLogger(HeadlessServer.class);

    private final Config config;
    private final TorrentSessionManager sessionManager;
    private final WebServer webServer;
    private final StreamingManager streamingManager;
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
        this.sessionManager = new TorrentSessionManager(config);

        TorrentController torrentController = new TorrentController(sessionManager);
        PeerController peerController = new PeerController(sessionManager);
        StatsController statsController = new StatsController(sessionManager);

        RestRouter router = new RestRouter(torrentController, peerController, statsController,
                new SettingsController(sessionManager, store));
        AuthManager authManager = new AuthManager(config.getWebPassword());

        this.streamingManager = new StreamingManager(config.getStreamPort());
        this.webServer = new WebServer(config, router, authManager, sessionManager::getAllSessions);
        this.webServer.setStreamEndpoint(new StreamEndpoint(streamingManager, sessionManager::getSession));
    }

    public void start() throws Exception {
        if (running) {
            return;
        }

        running = true;
        LoggingSettings.apply(config);
        webServer.start();
        streamingManager.start();

        logger.info("Headless server started");
        logger.info("REST API: http://localhost:%d/api", config.getWebPort());
        logger.info("WebSocket: ws://localhost:%d", config.getWebSocketPort());
        logger.info("Media streams: http://127.0.0.1:%d/stream/{infoHash}/{fileIndex}", streamingManager.getPort());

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
        streamingManager.stop();
        webServer.stop();
        sessionManager.shutdown();
        logger.info("Headless server stopped");
    }

    public TorrentSessionManager getSessionManager() {
        return sessionManager;
    }

    public StreamingManager getStreamingManager() {
        return streamingManager;
    }

    public WebServer getWebServer() {
        return webServer;
    }

    public static void main(String[] args) throws Exception {
        java.nio.file.Path configFile = ConfigStore.DEFAULT_FILE;
        for (int i = 0; i < args.length - 1; i++) {
            if (args[i].equals("--config")) {
                configFile = java.nio.file.Paths.get(args[i + 1]);
            }
        }
        ConfigStore store = new ConfigStore(configFile);
        Config config = store.load();

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--config" -> i++;
                case "--port" -> config.setWebPort(Integer.parseInt(args[++i]));
                case "--stream-port" -> config.setStreamPort(Integer.parseInt(args[++i]));
                case "--ws-port" -> config.setWebSocketPort(Integer.parseInt(args[++i]));
                case "--password" -> config.setWebPassword(args[++i]);
                case "--download-dir" -> config.setDownloadDirectory(args[++i]);
            }
        }

        new HeadlessServer(config, store).start();
    }
}
