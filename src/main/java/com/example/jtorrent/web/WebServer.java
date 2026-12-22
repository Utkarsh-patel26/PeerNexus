package com.example.jtorrent.web;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.logging.Logger;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class WebServer {

    private static final Logger logger = Logger.getLogger(WebServer.class);
    private static final int MAX_PENDING_HTTP_REQUESTS = 128;

    private final int port;
    private final AuthManager authManager;
    private final RestRouter router;
    private final WebSocketStatsPublisher statsPublisher;
    private final ExecutorService executor;
    private final TransferStatsTicker statsTicker;
    private volatile java.util.function.Supplier<java.util.Map<String, Boolean>> health = () -> java.util.Map.of("rest", true);
    private final java.util.concurrent.ScheduledExecutorService tickScheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "transfer-stats-ticker");
                t.setDaemon(true);
                return t;
            });
    private HttpServer server;
    private volatile java.nio.file.Path uiDirectory;
    private volatile java.net.InetAddress bindAddress;
    private volatile StreamEndpoint streamEndpoint;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public WebServer(Config config, RestRouter router, AuthManager authManager) {
        this(config, router, authManager, java.util.List::of);
    }

    /**
     * Create a server that also streams transfer statistics of the given sessions over WebSocket.
     *
     * @param config      configuration (web and WebSocket ports, 0 picks a free port)
     * @param router      REST router
     * @param authManager authentication
     * @param sessions    sessions whose statistics are published each second
     */
    public WebServer(Config config, RestRouter router, AuthManager authManager,
            java.util.function.Supplier<java.util.Collection<com.example.jtorrent.core.TorrentSession>> sessions) {
        this.port = config.getWebPort();
        this.router = router;
        this.authManager = authManager;
        this.statsPublisher = new WebSocketStatsPublisher(config.getWebSocketPort());
        this.statsPublisher.setAccess(authManager);
        this.statsTicker = new TransferStatsTicker(sessions, tickScheduler);
        this.executor = requestExecutor();
    }

    static ThreadPoolExecutor requestExecutor() {
        int workers = Runtime.getRuntime().availableProcessors() * 2;
        // Preserve burst capacity. Let idle workers retire when the dashboard stops polling in the tray.
        ThreadPoolExecutor requests = new ThreadPoolExecutor(workers, workers, 2, TimeUnit.MINUTES,
                new ArrayBlockingQueue<>(MAX_PENDING_HTTP_REQUESTS));
        requests.allowCoreThreadTimeOut(true);
        return requests;
    }

    /**
     * Refuse a setup that lets other computers in with no password.
     *
     * @throws IllegalStateException when there is no password and the server would listen beyond this computer
     */
    public void requirePasswordIfReachable() {
        if (authManager.isOpen() && WebCredentials.reachableFromElsewhere(bindAddress == null ? null : bindAddress.getHostAddress())) {
            throw new IllegalStateException("The server will not start without a password while other computers can reach "
                    + "it. Set a password, or listen on this computer only with --bind 127.0.0.1.");
        }
    }

    private com.example.jtorrent.watchparty.MovieService movies;

    /**
     * Serve the shared movies at {@code /movie/<link>}, without a password: the link is the key. Call before {@link #start()}.
     *
     * @param service the shared movies
     */
    public void setMovies(com.example.jtorrent.watchparty.MovieService service) {
        this.movies = service;
    }

    public void start() throws IOException {
        requirePasswordIfReachable();
        if (running.getAndSet(true)) {
            return;
        }

        server = HttpServer.create(bindAddress == null ? new InetSocketAddress(port) : new InetSocketAddress(bindAddress, port), 0);
        server.setExecutor(executor);

        server.createContext("/health", this::handleHealth);
        server.createContext("/api/torrents", new AuthenticatedHandler(this::handleTorrents));
        server.createContext("/api/stats", new AuthenticatedHandler(this::handleStats));
        server.createContext("/api/settings", new AuthenticatedHandler(this::handleRouted));
        server.createContext("/api/peers", new AuthenticatedHandler(this::handlePeers));
        server.createContext("/api/metrics", new AuthenticatedHandler(this::handleRouted));
        server.createContext("/api/diagnostics", new AuthenticatedHandler(this::handleRouted));
        server.createContext("/api/blocklist", new AuthenticatedHandler(this::handleRouted));
        server.createContext("/api/network", new AuthenticatedHandler(this::handleRouted));
        server.createContext("/api/shares", new AuthenticatedHandler(this::handleRouted));
        server.createContext("/api/player", new AuthenticatedHandler(this::handleRouted));
        server.createContext("/api/rooms", new AuthenticatedHandler(this::handleRouted));
        if (movies != null) {
            server.createContext("/movie/", new MovieHandler(movies));
        }
        if (uiDirectory != null) {
            server.createContext("/", new StaticSite(uiDirectory));
            logger.info("Serving the interface from %s: open http://localhost:%d/", uiDirectory, port);
        }

        server.start();
        statsPublisher.start();
        statsTicker.start();

        logger.info("Web server started on port %d", port);
    }

    public void stop() {
        if (!running.getAndSet(false)) {
            return;
        }

        if (server != null) {
            server.stop(0);
        }
        statsTicker.stop();
        tickScheduler.shutdownNow();
        statsPublisher.stop();
        executor.shutdown();

        logger.info("Web server stopped");
    }

    /**
     * Serve the built browser interface from this folder at {@code /}, on the same address as the API. Call before
     * {@link #start()}. Without it the server answers only the API.
     *
     * @param directory folder that holds {@code index.html}
     */
    public void setUiDirectory(java.nio.file.Path directory) {
        this.uiDirectory = directory;
    }

    /**
     * Listen on one address only, for example {@code 127.0.0.1} so that nothing but this computer can connect. Call
     * before {@link #start()}. The default is every address.
     *
     * @param address a host name or address
     */
    public void setBindAddress(String address) {
        try {
            this.bindAddress = address == null || address.isBlank() ? null : java.net.InetAddress.getByName(address);
        } catch (java.net.UnknownHostException e) {
            throw new IllegalArgumentException("Unknown address: " + address, e);
        }
        this.statsPublisher.setBindAddress(this.bindAddress);
    }

    /**
     * The WebSocket port actually bound.
     *
     * @return port
     */
    public int getWebSocketPort() {
        return statsPublisher.getPort();
    }

    /**
     * Report these subsystems on {@code /health}: 200 {@code ok} when all run, 503 {@code degraded} otherwise.
     *
     * @param health name of each subsystem and whether it runs
     */
    public void setHealth(java.util.function.Supplier<java.util.Map<String, Boolean>> health) {
        this.health = health;
    }

    /**
     * Whether the once-a-second statistics ticker runs.
     *
     * @return true while it publishes
     */
    public boolean isTickerRunning() {
        return statsTicker.isRunning();
    }

    public boolean isRunning() {
        return running.get();
    }

    public WebSocketStatsPublisher getStatsPublisher() {
        return statsPublisher;
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        java.util.Map<String, Boolean> subsystems = health.get();
        boolean healthy = subsystems.values().stream().allMatch(up -> up);
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("status", healthy ? "ok" : "degraded");
        body.put("subsystems", subsystems);
        body.put("version", com.example.jtorrent.util.BuildInfo.version());
        byte[] bytes = com.example.jtorrent.util.Json.write(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(healthy ? 200 : 503, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /**
     * Serve file streams under {@code /api/torrents/{hash}/files/{index}/stream}.
     *
     * @param endpoint the stream endpoint
     */
    public void setStreamEndpoint(StreamEndpoint endpoint) {
        this.streamEndpoint = endpoint;
    }

    /**
     * The HTTP port actually bound.
     *
     * @return port, or -1 if not started
     */
    public int getPort() {
        return server == null ? -1 : server.getAddress().getPort();
    }

    private void handleTorrents(HttpExchange exchange) throws IOException {
        StreamEndpoint endpoint = streamEndpoint;
        if (endpoint != null && StreamEndpoint.matches(exchange.getRequestURI().getPath())) {
            endpoint.handle(exchange);
            return;
        }
        handleRouted(exchange);
    }

    private void handleRouted(HttpExchange exchange) throws IOException {
        String response;
        try {
            response = router.route(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), exchange);
        } catch (HttpStatusException e) {
            if (e.status() == 413) {
                exchange.getResponseHeaders().set("Connection", "close");
            }
            sendError(exchange, e.status(), e.getMessage());
            return;
        } catch (com.example.jtorrent.util.JsonException e) {
            sendError(exchange, 400, e.getMessage());
            return;
        } catch (RuntimeException e) {
            // the caller gets the reason as an error answer, not a connection that closes with no reply
            logger.warn("%s %s failed: %s", exchange.getRequestMethod(), exchange.getRequestURI().getPath(), e.getMessage());
            sendError(exchange, 500, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return;
        }
        sendResponse(exchange, response);
    }

    private void sendError(HttpExchange exchange, int status, String message) throws IOException {
        byte[] bytes = JsonResponse.error(message).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void handleStats(HttpExchange exchange) throws IOException {
        String response = router.route("GET", "/api/stats", exchange);
        sendResponse(exchange, response);
    }

    private void handlePeers(HttpExchange exchange) throws IOException {
        String response = router.route("GET", exchange.getRequestURI().getPath(), exchange);
        sendResponse(exchange, response);
    }

    private void sendResponse(HttpExchange exchange, String response) throws IOException {
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        if (!exchange.getResponseHeaders().containsKey("Content-Type")) {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
        }
        if (exchange.getResponseCode() == -1) {
            exchange.sendResponseHeaders(200, bytes.length);
        }
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private class AuthenticatedHandler implements HttpHandler {
        private final HttpHandler delegate;

        AuthenticatedHandler(HttpHandler delegate) {
            this.delegate = delegate;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            // a page from another site may not use the API, whatever the password: its browser says where it came from
            if (!Origins.sameSite(exchange.getRequestHeaders().getFirst("Origin"), exchange.getRequestHeaders().getFirst("Host"))) {
                sendError(exchange, 403, "This page may not use the API");
                return;
            }
            String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
            if (!authManager.authenticate(authHeader)) {
                exchange.sendResponseHeaders(401, 0);
                exchange.getResponseBody().close();
                return;
            }
            delegate.handle(exchange);
        }
    }
}
