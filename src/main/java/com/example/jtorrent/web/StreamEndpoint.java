package com.example.jtorrent.web;

import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.streaming.RangeResponder;
import com.example.jtorrent.streaming.StreamingManager;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** {@code GET|HEAD /api/torrents/{hash}/files/{index}/stream}: a file of a (still downloading) torrent with Range support. */
public final class StreamEndpoint {

    private static final Pattern PATH = Pattern.compile("^/api/torrents/([^/]+)/files/(\\d+)/stream/?$");

    private final StreamingManager streaming;
    private final Function<String, TorrentSession> sessions;

    public StreamEndpoint(StreamingManager streaming, Function<String, TorrentSession> sessions) {
        this.streaming = streaming;
        this.sessions = sessions;
    }

    /**
     * Whether a request path addresses a stream.
     *
     * @param path request path
     * @return true if this endpoint handles it
     */
    public static boolean matches(String path) {
        return PATH.matcher(path).matches();
    }

    /**
     * Answer a stream request (the caller has already authenticated it).
     *
     * @param exchange the request
     * @throws IOException if the response cannot be written
     */
    public void handle(HttpExchange exchange) throws IOException {
        Matcher matcher = PATH.matcher(exchange.getRequestURI().getPath());
        if (!matcher.matches()) {
            send(exchange, 404, "Not found");
            return;
        }
        String hash = matcher.group(1);
        int index = Integer.parseInt(matcher.group(2));
        TorrentSession session = sessions.apply(hash);
        if (session == null) {
            send(exchange, 404, "Torrent not found");
            return;
        }
        if (session.getTorrentFile() == null || !session.isRunning()) {
            send(exchange, 409, "The torrent is not running yet; its metadata or pieces are not available");
            return;
        }
        if (index >= session.getTorrentFile().files().size()) {
            send(exchange, 404, "File not found");
            return;
        }
        streaming.startStreaming(session, index);
        RangeResponder.serve(exchange, streaming, session.getTorrentFile().infoHashHex(), index);
    }

    private static void send(HttpExchange exchange, int code, String message) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(code, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
