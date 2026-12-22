package com.example.jtorrent.web;

import com.example.jtorrent.events.DhtStatsEvent;
import com.example.jtorrent.events.EventBus;
import com.example.jtorrent.events.TorrentAddedEvent;
import com.example.jtorrent.events.TorrentRemovedEvent;
import com.example.jtorrent.events.TorrentStateChangedEvent;
import com.example.jtorrent.events.TransferStatsEvent;
import com.example.jtorrent.events.TorrentEvent;
import com.example.jtorrent.logging.Logger;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class WebSocketStatsPublisher {

    private static final Logger logger = Logger.getLogger(WebSocketStatsPublisher.class);
    private static final int MAX_CLIENTS = 64;
    private static final int MAX_HEADERS = 16 * 1024;
    private static final int HANDSHAKE_MILLIS = 5_000;
    private static final int MAX_INBOUND_FRAME = 16 * 1024;
    private static final int MAX_PENDING_BYTES = 512 * 1024;

    private final int port;
    private final Set<WebSocketConnection> connections = ConcurrentHashMap.newKeySet();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private volatile ServerSocket serverSocket;
    private volatile java.net.InetAddress bindAddress;
    private volatile AuthManager access;

    public WebSocketStatsPublisher(int port) {
        this.port = port;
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
        ServerSocket listener = serverSocket;
        return listener != null ? listener.getLocalPort() : port;
    }

    /**
     * Whether the server socket is accepting clients.
     *
     * @return true while started
     */
    public boolean isRunning() {
        return serverSocket != null;
    }

    public synchronized void start() {
        if (isRunning()) {
            return;
        }

        try {
            ServerSocket listener = new ServerSocket(port, 50, bindAddress);
            serverSocket = listener;
            subscribeToEvents();
            Thread.ofPlatform().daemon().name("WebSocket-Accept").start(() -> acceptLoop(listener));
            logger.info("WebSocket server started on port %d", port);
        } catch (IOException e) {
            logger.error("Failed to start WebSocket server: %s", e.getMessage());
        }
    }

    public synchronized void stop() {
        ServerSocket listener = serverSocket;
        if (listener == null) {
            return;
        }

        serverSocket = null;
        closeQuietly(listener);

        EventBus.getInstance().unsubscribe(TransferStatsEvent.class, statsListener);
        EventBus.getInstance().unsubscribe(TorrentAddedEvent.class, torrentListener);
        EventBus.getInstance().unsubscribe(TorrentRemovedEvent.class, torrentListener);
        EventBus.getInstance().unsubscribe(TorrentStateChangedEvent.class, stateListener);
        EventBus.getInstance().unsubscribe(DhtStatsEvent.class, dhtListener);
        EventBus.getInstance().unsubscribe(com.example.jtorrent.events.RoomActivityEvent.class, roomListener);
        connections.clear();
        sockets.forEach(WebSocketStatsPublisher::closeQuietly);
        sockets.clear();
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
    public boolean announceLink(String link) {
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "link");
        message.put("link", link);
        return enqueueBroadcast(com.example.jtorrent.util.Json.write(message));
    }

    public void broadcast(String message) {
        enqueueBroadcast(message);
    }

    private boolean enqueueBroadcast(String message) {
        boolean delivered = false;
        if (connections.isEmpty()) {
            return false;
        }
        byte[] frame = createFrame(0x81, message.getBytes(StandardCharsets.UTF_8));
        for (WebSocketConnection conn : connections) {
            if (!conn.enqueue(frame)) {
                connections.remove(conn);
                closeQuietly(conn.socket);
            } else {
                delivered = true;
            }
        }
        return delivered;
    }

    private void acceptLoop(ServerSocket listener) {
        while (listener == serverSocket) {
            try {
                Socket socket = listener.accept();
                if (!admit(listener, socket)) {
                    closeQuietly(socket);
                }
            } catch (IOException e) {
                if (listener == serverSocket) {
                    logger.error("Accept error: %s", e.getMessage());
                }
            }
        }
    }

    private synchronized boolean admit(ServerSocket listener, Socket socket) {
        if (listener != serverSocket || sockets.size() >= MAX_CLIENTS) {
            return false;
        }
        sockets.add(socket);
        Thread.ofVirtual().name("websocket-client").start(() -> handleConnection(socket));
        return true;
    }

    private void handleConnection(Socket socket) {
        try (socket) {
            socket.setSoTimeout(HANDSHAKE_MILLIS);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            String response = handshakeResponse(readUpgrade(in));
            if (response == null) {
                return;
            }
            byte[] header = response.getBytes(StandardCharsets.UTF_8);
            if (!response.startsWith("HTTP/1.1 101")) {
                socket.getOutputStream().write(header);
                return;
            }
            socket.setSoTimeout(0);
            WebSocketConnection conn = new WebSocketConnection(socket);
            if (!register(conn)) {
                return;
            }
            Thread writer = Thread.ofVirtual().name("websocket-writer").start(() -> conn.writeFrames(header));
            try {
                conn.readFrames(in);
            } finally {
                connections.remove(conn);
                writer.interrupt();
            }
        } catch (IOException e) {
            logger.debug("WebSocket connection error: %s", e.getMessage());
        } finally {
            sockets.remove(socket);
        }
    }

    private synchronized boolean register(WebSocketConnection conn) {
        // A stopped listener has already withdrawn its sockets, even if a new listener has started.
        return sockets.contains(conn.socket) && connections.add(conn);
    }

    private static String readUpgrade(DataInputStream in) throws IOException {
        byte[] request = new byte[MAX_HEADERS];
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HANDSHAKE_MILLIS);
        for (int i = 0; i < request.length && System.nanoTime() - deadline < 0; i++) {
            int next = in.read();
            if (next < 0) {
                return "";
            }
            request[i] = (byte) next;
            if (i >= 3 && next == '\n' && request[i - 1] == '\r' && request[i - 2] == '\n' && request[i - 3] == '\r') {
                return new String(request, 0, i + 1, StandardCharsets.ISO_8859_1);
            }
        }
        return "";
    }

    /** Read the upgrade request; returns the reply to send, or null to drop the connection. */
    private String handshakeResponse(String request) {
        if (!request.startsWith("GET ")) {
            return null;
        }
        Map<String, String> headers = new HashMap<>();
        for (String line : request.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                headers.putIfAbsent(line.substring(0, colon).toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
            }
        }
        String key = headers.get("sec-websocket-key");
        String connection = headers.getOrDefault("connection", "");
        if (!"websocket".equalsIgnoreCase(headers.get("upgrade")) || !"13".equals(headers.get("sec-websocket-version"))
                || java.util.Arrays.stream(connection.split(",")).noneMatch(token -> "upgrade".equalsIgnoreCase(token.trim()))
                || key == null || !validKey(key)) {
            return null;
        }

        // a page from another site may not read what this computer downloads
        if (!Origins.sameHost(headers.get("origin"), headers.get("host"))) {
            return refusal("403 Forbidden");
        }
        String offered = headers.get("sec-websocket-protocol");
        String chosen = null;
        AuthManager auth = access;
        if (auth != null) {
            // a client that is not a browser may send the same Authorization header as for the REST API
            String basic = headers.get("authorization");
            for (String protocol : offered == null ? new String[0] : offered.split("\\s*,\\s*")) {
                if (protocol.startsWith("pn-basic.")) {
                    try {
                        basic = "Basic " + Base64.getEncoder().encodeToString(Base64.getUrlDecoder().decode(protocol.substring(9)));
                        chosen = protocol;
                    } catch (IllegalArgumentException e) {
                        basic = null;
                        chosen = null;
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

    private static boolean validKey(String key) {
        try {
            return Base64.getDecoder().decode(key).length == 16;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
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

    private static byte[] createFrame(int opcode, byte[] payload) {
        int length = payload.length;

        byte[] frame;
        if (length <= 125) {
            frame = new byte[2 + length];
            frame[1] = (byte) length;
            System.arraycopy(payload, 0, frame, 2, length);
        } else if (length <= 65535) {
            frame = new byte[4 + length];
            frame[1] = (byte) 126;
            frame[2] = (byte) ((length >> 8) & 0xFF);
            frame[3] = (byte) (length & 0xFF);
            System.arraycopy(payload, 0, frame, 4, length);
        } else {
            frame = new byte[10 + length];
            frame[1] = (byte) 127;
            for (int i = 0; i < 8; i++) {
                frame[2 + i] = (byte) ((long) length >>> (56 - i * 8));
            }
            System.arraycopy(payload, 0, frame, 10, length);
        }
        frame[0] = (byte) opcode;
        return frame;
    }

    private void onTransferStats(TransferStatsEvent event) {
        if (connections.isEmpty()) {
            return;
        }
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
        if (connections.isEmpty()) {
            return;
        }
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "state");
        message.put("hash", bytesToHex(event.getInfoHash()));
        message.put("oldStatus", String.valueOf(event.getOldStatus()));
        message.put("newStatus", String.valueOf(event.getNewStatus()));
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    private void onDhtStats(DhtStatsEvent event) {
        if (connections.isEmpty()) {
            return;
        }
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "dht");
        message.put("nodes", event.getNodeCount());
        message.put("queriesPerSecond", event.getQueriesPerSecond());
        message.put("peers", event.getPeersInDatabase());
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    private void onRoomActivity(com.example.jtorrent.events.RoomActivityEvent event) {
        if (connections.isEmpty()) {
            return;
        }
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "room");
        message.putAll(event.getMessage());
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    private void onTorrentEvent(TorrentEvent event) {
        if (connections.isEmpty()) {
            return;
        }
        java.util.Map<String, Object> message = new java.util.LinkedHashMap<>();
        message.put("type", "torrent");
        message.put("event", event.getClass().getSimpleName());
        message.put("hash", bytesToHex(event.getInfoHash()));
        broadcast(com.example.jtorrent.util.Json.write(message));
    }

    private static String bytesToHex(byte[] bytes) {
        return bytes == null ? "" : HexFormat.of().formatHex(bytes);
    }

    private static void closeQuietly(java.io.Closeable resource) {
        try {
            resource.close();
        } catch (IOException ignored) {
        }
    }

    private static final class WebSocketConnection {
        private final Socket socket;
        private final ArrayBlockingQueue<byte[]> pending = new ArrayBlockingQueue<>(256);
        private final AtomicInteger pendingBytes = new AtomicInteger();

        WebSocketConnection(Socket socket) {
            this.socket = socket;
        }

        boolean enqueue(byte[] frame) {
            if (pendingBytes.addAndGet(frame.length) <= MAX_PENDING_BYTES && pending.offer(frame)) {
                return true;
            }
            pendingBytes.addAndGet(-frame.length);
            return false;
        }

        void writeFrames(byte[] header) {
            try {
                OutputStream out = socket.getOutputStream();
                out.write(header);
                while (!socket.isClosed()) {
                    byte[] frame = pending.take();
                    out.write(frame);
                    pendingBytes.addAndGet(-frame.length);
                }
            } catch (IOException ignored) {
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                closeQuietly(socket);
            }
        }

        void readFrames(DataInputStream in) throws IOException {
            for (int flags = in.read(); flags >= 0; flags = in.read()) {
                int sizes = in.readUnsignedByte();
                int opcode = flags & 0x0F;
                int sizeCode = sizes & 0x7F;
                if ((sizes & 0x80) == 0 || (flags & 0x70) != 0 || opcode > 10 || (opcode > 2 && opcode < 8)
                        || (opcode >= 8 && ((flags & 0x80) == 0 || sizeCode > 125))) {
                    return;
                }
                long length = switch (sizeCode) {
                    case 126 -> in.readUnsignedShort();
                    case 127 -> in.readLong();
                    default -> sizeCode;
                };
                if (length < 0 || length > MAX_INBOUND_FRAME || opcode == 8) {
                    return;
                }
                if (opcode == 9) {
                    byte[] mask = new byte[4];
                    in.readFully(mask);
                    byte[] payload = new byte[(int) length];
                    in.readFully(payload);
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= mask[i % mask.length];
                    }
                    if (!enqueue(createFrame(0x8A, payload))) {
                        return;
                    }
                } else {
                    // This stream publishes events. It has no client-to-server application messages.
                    in.skipNBytes(length + 4);
                }
            }
        }
    }
}
