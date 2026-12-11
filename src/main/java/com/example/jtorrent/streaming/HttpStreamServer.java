package com.example.jtorrent.streaming;

import com.example.jtorrent.logging.Logger;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Local HTTP server for media players: {@code GET /stream/{infoHash}/{fileIndex}} with Range support. It listens on the
 * loopback interface only (players run on the same machine); the authenticated REST endpoint
 * {@code /api/torrents/{hash}/files/{index}/stream} serves remote clients.
 */
public class HttpStreamServer {

    private static final Logger logger = Logger.getLogger(HttpStreamServer.class);

    private final int port;
    private final StreamingManager streamingManager;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ExecutorService executor;
    private HttpServer server;

    public HttpStreamServer(int port, StreamingManager streamingManager) {
        this.port = port;
        this.streamingManager = streamingManager;
    }

    public void start() throws IOException {
        if (running.getAndSet(true)) {
            return;
        }

        executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "stream-http");
            t.setDaemon(true);
            return t;
        });
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.setExecutor(executor);
        server.createContext("/stream", new StreamHandler());
        server.start();

        logger.info("HTTP stream server started on port %d", server.getAddress().getPort());
    }

    /**
     * The port the server listens on.
     *
     * @return port, or -1 if not started
     */
    public int getPort() {
        return server == null || !running.get() ? -1 : server.getAddress().getPort();
    }

    public void stop() {
        if (!running.getAndSet(false)) {
            return;
        }

        if (server != null) {
            server.stop(0);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        logger.info("HTTP stream server stopped");
    }

    private class StreamHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String[] parts = exchange.getRequestURI().getPath().split("/");
            if (parts.length != 4) {
                sendError(exchange, 400, "Invalid path. Use /stream/{hash}/{fileIndex}");
                return;
            }
            int fileIndex;
            try {
                fileIndex = Integer.parseInt(parts[3]);
            } catch (NumberFormatException e) {
                sendError(exchange, 400, "Invalid file index");
                return;
            }
            RangeResponder.serve(exchange, streamingManager, parts[2], fileIndex);
        }

        private void sendError(HttpExchange exchange, int code, String message) throws IOException {
            byte[] response = message.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            }
        }
    }
}
