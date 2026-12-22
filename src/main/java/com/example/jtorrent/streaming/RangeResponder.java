package com.example.jtorrent.streaming;

import com.example.jtorrent.logging.Logger;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Answers GET and HEAD requests for one file of a torrent with HTTP Range support (RFC 7233): 200 for the whole file, 206
 * with {@code Content-Range} for a single satisfiable range, 416 for an unsatisfiable one. Ranges it cannot make sense of
 * (several ranges, malformed or reversed ones) are ignored, which the RFC allows, and the whole file is sent.
 */
public final class RangeResponder {

    private static final Logger logger = Logger.getLogger(RangeResponder.class);
    private static final int CHUNK_SIZE = 256 * 1024;
    private static final Pattern RANGE = Pattern.compile("^(\\d*)-(\\d*)$");

    private RangeResponder() {
    }

    /** A byte range, both ends inclusive. */
    record Range(long start, long end) {
        long length() {
            return end - start + 1;
        }
    }

    /** Marker for a range that no byte of the file satisfies. */
    static final Range UNSATISFIABLE = new Range(-1, -1);

    /**
     * Interpret a Range header.
     *
     * @param header the header value, may be null
     * @param size file size
     * @return the range to send, {@link #UNSATISFIABLE}, or null to ignore the header and send everything
     */
    static Range parse(String header, long size) {
        if (header == null || !header.startsWith("bytes=") || size <= 0) {
            return null;
        }
        String spec = header.substring("bytes=".length()).trim();
        if (spec.contains(",")) {
            return null;
        }
        Matcher matcher = RANGE.matcher(spec);
        if (!matcher.matches() || (matcher.group(1).isEmpty() && matcher.group(2).isEmpty())) {
            return null;
        }
        try {
            if (matcher.group(1).isEmpty()) {
                long suffix = Long.parseLong(matcher.group(2));
                if (suffix == 0) {
                    return UNSATISFIABLE;
                }
                return new Range(Math.max(0, size - suffix), size - 1);
            }
            long start = Long.parseLong(matcher.group(1));
            boolean openEnded = matcher.group(2).isEmpty();
            long end = openEnded ? Long.MAX_VALUE : Long.parseLong(matcher.group(2));
            if (end < start) {
                return null;
            }
            if (start >= size) {
                return UNSATISFIABLE;
            }
            return new Range(start, Math.min(end, size - 1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Answer a request for a file.
     *
     * @param exchange the request
     * @param manager where the bytes come from
     * @param hash info hash of the torrent
     * @param fileIndex index of the file in the torrent
     * @throws IOException if the response cannot be written
     */
    public static void serve(HttpExchange exchange, StreamingManager manager, String hash, int fileIndex)
            throws IOException {
        String method = exchange.getRequestMethod();
        boolean head = "HEAD".equalsIgnoreCase(method);
        if (!head && !"GET".equalsIgnoreCase(method)) {
            exchange.getResponseHeaders().set("Allow", "GET, HEAD");
            sendText(exchange, 405, "Method not allowed");
            return;
        }
        long size = manager.getFileSize(hash, fileIndex);
        if (size < 0) {
            sendText(exchange, 404, "File not found");
            return;
        }

        Range range = parse(exchange.getRequestHeaders().getFirst("Range"), size);
        if (range == UNSATISFIABLE) {
            exchange.getResponseHeaders().set("Content-Range", "bytes */" + size);
            exchange.sendResponseHeaders(416, -1);
            exchange.close();
            return;
        }
        boolean partial = range != null;
        long start = partial ? range.start() : 0;
        long length = partial ? range.length() : size;

        exchange.getResponseHeaders().set("Content-Type", MimeTypes.forFileName(manager.getFileName(hash, fileIndex)));
        exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
        exchange.getResponseHeaders().set("Content-Length", String.valueOf(length));
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        if (partial) {
            exchange.getResponseHeaders().set("Content-Range",
                    String.format("bytes %d-%d/%d", range.start(), range.end(), size));
        }
        int status = partial ? 206 : 200;

        if (head || length == 0) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }

        // Fetch the first chunk before committing to a status line, so a stalled download can still answer 504
        StreamingManager.StreamingSession stream = manager.getSession(hash, fileIndex);
        if (stream == null) {
            sendText(exchange, 404, "Stream closed");
            return;
        }
        long token = stream.beginRange();
        byte[] first;
        try {
            first = stream.readRange(token, start, (int) Math.min(CHUNK_SIZE, length));
        } catch (TimeoutException e) {
            exchange.getResponseHeaders().remove("Content-Length");
            sendText(exchange, 504, "The data is not downloaded yet; try again shortly");
            return;
        } catch (Exception e) {
            logger.error("Stream error: %s", e.getMessage());
            exchange.getResponseHeaders().remove("Content-Length");
            sendText(exchange, 500, String.valueOf(e.getMessage()));
            return;
        }

        exchange.sendResponseHeaders(status, length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(first);
            long sent = first.length;
            while (sent < length) {
                byte[] data = stream.readRange(token, start + sent, (int) Math.min(CHUNK_SIZE, length - sent));
                if (data.length == 0) {
                    break;
                }
                out.write(data);
                sent += data.length;
            }
            out.flush();
        } catch (IOException e) {
            logger.debug("Stream client went away: %s", e.getMessage());
        } catch (Exception e) {
            logger.warn("Stream aborted: %s", e.getMessage());
            exchange.close();
        }
    }

    private static void sendText(HttpExchange exchange, int code, String message) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(code, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
