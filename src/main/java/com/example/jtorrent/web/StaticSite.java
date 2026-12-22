package com.example.jtorrent.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/**
 * Serves the built browser interface from one folder, on the same address as the API, so the page needs no cross-site
 * permissions. Every address that is not a file and not an API address gets the start page, which is how the page's own
 * routes work after a reload.
 */
final class StaticSite implements HttpHandler {

    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"), Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("mjs", "text/javascript; charset=utf-8"), Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("json", "application/json; charset=utf-8"), Map.entry("svg", "image/svg+xml"),
            Map.entry("png", "image/png"), Map.entry("webp", "image/webp"), Map.entry("jpg", "image/jpeg"),
            Map.entry("ico", "image/x-icon"), Map.entry("woff2", "font/woff2"), Map.entry("woff", "font/woff"),
            Map.entry("txt", "text/plain; charset=utf-8"), Map.entry("webmanifest", "application/manifest+json"),
            Map.entry("map", "application/json"));

    /** No script, style or connection from anywhere else; tile pictures are data addresses, styles are inline. */
    private static final String POLICY = "default-src 'self'; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline'; "
            + "font-src 'self'; connect-src 'self' ws: wss:; object-src 'none'; base-uri 'none'; form-action 'self'; "
            + "frame-ancestors 'none'";

    private final Path root;
    private final Path realRoot;

    StaticSite(Path root) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        this.realRoot = this.root.toRealPath();
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if (!method.equals("GET") && !method.equals("HEAD")) {
            reply(exchange, 405, "application/json", JsonResponse.error("Method not allowed").getBytes(StandardCharsets.UTF_8),
                    method.equals("HEAD"));
            return;
        }
        boolean head = method.equals("HEAD");
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/api") || path.startsWith("/api/") || path.startsWith("/stream/") || path.equals("/health")) {
            reply(exchange, 404, "application/json", JsonResponse.error("Not found").getBytes(StandardCharsets.UTF_8), head);
            return;
        }
        Path file = resolve(path);
        if (file == null) {
            file = notAFile(path) ? root.resolve("index.html") : null;
        }
        if (file == null || !Files.isRegularFile(file) || !inside(file)) {
            reply(exchange, 404, "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8), head);
            return;
        }
        String name = file.getFileName().toString();
        String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        String type = TYPES.getOrDefault(extension, "application/octet-stream");
        exchange.getResponseHeaders().set("Cache-Control",
                path.startsWith("/assets/") ? "public, max-age=31536000, immutable" : "no-cache");
        if (extension.equals("html")) {
            exchange.getResponseHeaders().set("Content-Security-Policy", POLICY);
        }
        long size = Files.size(file);
        setRepresentationHeaders(exchange, type);
        exchange.getResponseHeaders().set("Content-Length", Long.toString(size));
        if (head || size == 0) {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        } else {
            try (var input = Files.newInputStream(file)) {
                exchange.sendResponseHeaders(200, size);
                try (OutputStream out = exchange.getResponseBody()) {
                    input.transferTo(out);
                }
            }
        }
    }

    /** The file an address names, or null when it names none or tries to leave the folder. */
    private Path resolve(String path) {
        String relative = path.equals("/") ? "index.html" : path.substring(1);
        if (relative.indexOf('\\') >= 0 || relative.indexOf('\0') >= 0 || relative.indexOf(':') >= 0 || relative.startsWith("/")) {
            return null;
        }
        Path candidate = root.resolve(relative).normalize();
        if (!candidate.startsWith(root) || !Files.isRegularFile(candidate)) {
            return null;
        }
        return candidate;
    }

    /** True for an address inside the page's own routes: it has no file extension, so it is not a missing file. */
    private static boolean notAFile(String path) {
        if (path.contains("..") || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0 || path.indexOf(':') >= 0
                || path.startsWith("//")) {
            return false;
        }
        String last = path.substring(path.lastIndexOf('/') + 1);
        return !last.contains(".");
    }

    /** A link inside the folder must not lead out of it. */
    private boolean inside(Path file) {
        try {
            return file.toRealPath().startsWith(realRoot);
        } catch (IOException e) {
            return false;
        }
    }

    private static void reply(HttpExchange exchange, int status, String type, byte[] body, boolean head) throws IOException {
        setRepresentationHeaders(exchange, type);
        exchange.sendResponseHeaders(status, head ? -1 : body.length);
        if (!head) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        } else {
            exchange.close();
        }
    }

    private static void setRepresentationHeaders(HttpExchange exchange, String type) {
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", type);
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("X-Frame-Options", "DENY");
    }
}
