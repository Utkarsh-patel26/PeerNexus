package com.example.jtorrent.web;

import com.example.jtorrent.events.DhtStatsEvent;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.TorrentAddedEvent;
import com.example.jtorrent.events.TorrentRemovedEvent;
import com.example.jtorrent.events.TorrentStateChangedEvent;
import com.example.jtorrent.events.TransferStatsEvent;
import com.example.jtorrent.events.TorrentEvent;
import com.example.jtorrent.logging.Logger;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class WebSocketStatsPublisher {

    private static final Logger logger = Logger.getLogger(WebSocketStatsPublisher.class);

    private final int port;
    private final Set<WebSocketConnection> connections = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private volatile java.net.InetAddress bindAddress;
    private volatile AuthManager access;
    private Thread acceptThread;

    public WebSocketStatsPublisher(int port) {
        this.port = port;
        subscribeToEvents();
    }

    private final java.util.function.Consumer<TransferStatsEvent> statsListener = this::onTransferStats;
    private final java.util.function.Consumer<TorrentEvent> torrentListener = this::onTorrentEvent;
    private final java.util.function.Consumer<TorrentStateChangedEvent> stateListener = this::onStateChanged;
    private final java.util.function.Consumer<DhtStatsEvent> dhtListener = this::onDhtStats;
    private final java.util.function.Consumer<com.example.jtorrent.events.RoomActivityEvent> roomListener =
            this::onRoomActivity;

    private void subscribeToEvents() {
        EventBus.getInstance().subscribe(TransferStatsEvent.class, statsListener);
        EventBus.getInstance().subscribe(TorrentAddedEvent.class, torrentListener);
        EventBus.getInstance().subscribe(TorrentRemovedEvent.class, torrentListener);
        EventBus.getInstance().subscribe(TorrentStateChangedEvent.class, stateListener);
        EventBus.getInstance().subscribe(DhtStatsEvent.class, dhtListener);
        EventBus.getInstance().subscribe(com.example.jtorrent.events.RoomActivityEvent.class, roomListener);
    }

    /**
     * Listen on one address only. Call before {@link #start()}.
     *
     * @param address the address, null for every address
     */
    void setBindAddress(java.net.InetAddress address) {
        this.bindAddress = address;
    }

    /**
     * Ask for the web password on every connection. A browser cannot add a header to a WebSocket, so it sends the
     * credentials as the sub-protocol {@code pn-basic.<user:password in base64url>}, which the reply repeats.
     *
     * @param auth checks the credentials; with no password set every client is let in
     */
    void setAccess(AuthManager auth) {
        this.access = auth;
    }

    /**
     * The port the server socket is bound to.
     *
     * @return port, or the configured port when not started
     */
    public int getPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : port;
    }

    /**
     * Whether the server socket is accepting clients.
     *
     * @return true while started
     */
    public boolean isRunning() {
        return running.get();
    }

    public void start() {
        if (running.getAndSet(true)) {
            return;
        }

        try {
            serverSocket = new ServerSocket(port, 50, bindAddress);
            acceptThread = new Thread(this::acceptLoop, "WebSocket-Accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
            logger.info("WebSocket server started on port %d", port);
        } catch (IOException e) {
            logger.error("Failed to start WebSocket server: %s", e.getMessage());
            running.set(false);
        }
    }

    public void stop() {
        if (!running.getAndSet(false)) {
            return;
        }

        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
        }

        EventBus.getInstance().unsubscribe(TransferStatsEvent.class, statsListener);
        EventBus.getInstance().unsubscribe(TorrentAddedEvent.class, torrentListener);
        EventBus.getInstance().unsubscribe(TorrentRemovedEvent.class, torrentListener);
        EventBus.getInstance().unsubscribe(TorrentStateChangedEvent.class, stateListener);
        EventBus.getInstance().unsubscribe(DhtStatsEvent.class, dhtListener);
        EventBus.getInstance().unsubscribe(com.example.jtorrent.events.RoomActivityEvent.class, roomListener);
        connections.forEach(WebSocketConnection::close);
        connections.clear();
        executor.shutdown();
    }

    /**
     * How many clients are connected.
     *
     * @return the number of open connections
     */
    public int clientCount() {
        return connections.size();
    }

    /**
     * Tell every client that a link was opened from outside (a clicked {@code peernexus://} or magnet link), so the page
     * shows what it is before anything is added.
     *
     * @param link the link
     */
    public void announceLink(String link) {
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "link");
        message.put("link", link);
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    public void broadcast(String message) {
        byte[] frame = createTextFrame(message);
        connections.removeIf(conn -> !conn.send(frame));
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket socket = serverSocket.accept();
                executor.submit(() -> handleConnection(socket));
            } catch (IOException e) {
                if (running.get()) {
                    logger.error("Accept error: %s", e.getMessage());
                }
            }
        }
    }

    private void handleConnection(Socket socket) {
        try {
            String response = handshakeResponse(socket);
            if (response != null && !response.startsWith("HTTP/1.1 101")) {
                // a refusal is sent and the connection closed; it is never registered for the broadcasts
                socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8));
                socket.getOutputStream().flush();
                socket.close();
            } else if (response != null) {
                WebSocketConnection conn = new WebSocketConnection(socket);
                // registered before the reply is written, both under the lock every broadcast takes: a client that
                // has read the reply gets every later frame, and no frame can come before the reply
                synchronized (conn.out) {
                    connections.add(conn);
                    conn.out.write(response.getBytes(StandardCharsets.UTF_8));
                    conn.out.flush();
                }
                conn.readLoop(this::onMessage, () -> connections.remove(conn));
            }
        } catch (IOException e) {
            logger.debug("WebSocket connection error: %s", e.getMessage());
        }
    }

    /** Read the upgrade request; returns the reply to send, or null to drop the connection. */
    private String handshakeResponse(Socket socket) throws IOException {
        byte[] buffer = new byte[4096];
        int read = socket.getInputStream().read(buffer);
        if (read <= 0) {
            return null;
        }

        String request = new String(buffer, 0, read, StandardCharsets.UTF_8);
        String key = extractWebSocketKey(request);
        if (key == null) {
            return null;
        }

        // a page from another site may not read what this computer downloads
        if (!Origins.sameHost(header(request, "origin"), header(request, "host"))) {
            return refusal("403 Forbidden");
        }
        String offered = header(request, "sec-websocket-protocol");
        String chosen = null;
        AuthManager auth = access;
        if (auth != null) {
            // a client that is not a browser may send the same Authorization header as for the REST API
            String basic = header(request, "authorization");
            for (String protocol : offered == null ? new String[0] : offered.split("\\s*,\\s*")) {
                if (protocol.startsWith("pn-basic.")) {
                    chosen = protocol;
                    try {
                        basic = "Basic " + Base64.getEncoder().encodeToString(Base64.getUrlDecoder().decode(protocol.substring(9)));
                    } catch (IllegalArgumentException e) {
                        basic = null;
                    }
                }
            }
            if (!auth.authenticate(basic)) {
                return refusal("401 Unauthorized");
            }
        }

        String acceptKey = generateAcceptKey(key);
        String response = "HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                (chosen == null ? "" : "Sec-WebSocket-Protocol: " + chosen + "\r\n") +
                "Sec-WebSocket-Accept: " + acceptKey + "\r\n\r\n";
        return response;
    }

    private static String refusal(String status) {
        return "HTTP/1.1 " + status + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
    }

    /** Value of a request header, null when absent. */
    private static String header(String request, String name) {
        String prefix = name + ":";
        for (String line : request.split("\r\n")) {
            if (line.toLowerCase(java.util.Locale.ROOT).startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    private String extractWebSocketKey(String request) {
        for (String line : request.split("\r\n")) {
            if (line.toLowerCase().startsWith("sec-websocket-key:")) {
                return line.substring(18).trim();
            }
        }
        return null;
    }

    private String generateAcceptKey(String key) {
        try {
            String combined = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
            // RFC 6455 fixes SHA-1 for the opening handshake's accept key; it is not a security measure.
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(combined.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private byte[] createTextFrame(String message) {
        byte[] payload = message.getBytes(StandardCharsets.UTF_8);
        int length = payload.length;

        byte[] frame;
        if (length <= 125) {
            frame = new byte[2 + length];
            frame[0] = (byte) 0x81;
            frame[1] = (byte) length;
            System.arraycopy(payload, 0, frame, 2, length);
        } else if (length <= 65535) {
            frame = new byte[4 + length];
            frame[0] = (byte) 0x81;
            frame[1] = (byte) 126;
            frame[2] = (byte) ((length >> 8) & 0xFF);
            frame[3] = (byte) (length & 0xFF);
            System.arraycopy(payload, 0, frame, 4, length);
        } else {
            frame = new byte[10 + length];
            frame[0] = (byte) 0x81;
            frame[1] = (byte) 127;
            for (int i = 0; i < 8; i++) {
                frame[2 + i] = (byte) ((length >> (56 - i * 8)) & 0xFF);
            }
            System.arraycopy(payload, 0, frame, 10, length);
        }
        return frame;
    }

    private void onMessage(String message) {
        logger.debug("WebSocket received: %s", message);
    }

    private void onTransferStats(TransferStatsEvent event) {
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "stats");
        message.put("hash", bytesToHex(event.getInfoHash()));
        message.put("downloadRate", event.getDownloadRate());
        message.put("uploadRate", event.getUploadRate());
        message.put("downloaded", event.getDownloadedBytes());
        message.put("uploaded", event.getUploadedBytes());
        message.put("peers", event.getActivePeers());
        message.put("progress", event.getProgress());
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    private void onStateChanged(TorrentStateChangedEvent event) {
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "state");
        message.put("hash", bytesToHex(event.getInfoHash()));
        message.put("oldStatus", String.valueOf(event.getOldStatus()));
        message.put("newStatus", String.valueOf(event.getNewStatus()));
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    private void onDhtStats(DhtStatsEvent event) {
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "dht");
        message.put("nodes", event.getNodeCount());
        message.put("queriesPerSecond", event.getQueriesPerSecond());
        message.put("peers", event.getPeersInDatabase());
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    private void onRoomActivity(com.example.jtorrent.events.RoomActivityEvent event) {
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "room");
        message.putAll(event.getMessage());
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    private void onTorrentEvent(TorrentEvent event) {
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "torrent");
        message.put("event", event.getClass().getSimpleName());
        message.put("hash", bytesToHex(event.getInfoHash()));
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    private static String bytesToHex(byte[] bytes) {
        if (bytes == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static class WebSocketConnection {
        private final Socket socket;
        private final OutputStream out;

        WebSocketConnection(Socket socket) throws IOException {
            this.socket = socket;
            this.out = socket.getOutputStream();
        }

        boolean send(byte[] frame) {
            try {
                synchronized (out) {
                    out.write(frame);
                    out.flush();
                }
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        void readLoop(java.util.function.Consumer<String> onMessage, Runnable onClose) {
            try {
                byte[] buffer = new byte[8192];
                while (!socket.isClosed()) {
                    int read = socket.getInputStream().read(buffer);
                    if (read <= 0) {
                        break;
                    }
                    String message = decodeFrame(buffer, read);
                    if (message != null) {
                        onMessage.accept(message);
                    }
                }
            } catch (IOException ignored) {
            } finally {
                close();
                onClose.run();
            }
        }

        private String decodeFrame(byte[] buffer, int length) {
            if (length < 2) {
                return null;
            }
            int payloadLength = buffer[1] & 0x7F;
            int maskStart = 2;

            if (payloadLength == 126) {
                payloadLength = ((buffer[2] & 0xFF) << 8) | (buffer[3] & 0xFF);
                maskStart = 4;
            } else if (payloadLength == 127) {
                maskStart = 10;
            }

            byte[] mask = new byte[4];
            System.arraycopy(buffer, maskStart, mask, 0, 4);

            byte[] payload = new byte[payloadLength];
            for (int i = 0; i < payloadLength; i++) {
                payload[i] = (byte) (buffer[maskStart + 4 + i] ^ mask[i % 4]);
            }
            return new String(payload, StandardCharsets.UTF_8);
        }

        void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
