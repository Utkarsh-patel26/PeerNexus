package com.example.jtorrent.web;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RestRouter {
    private static final int MAX_JSON_BYTES = 1024 * 1024;
    // A supported 4 MiB torrent uses up to 5.34 MiB as base64, plus its JSON fields.
    private static final int MAX_TORRENT_JSON_BYTES = 6 * 1024 * 1024;

    private final Map<String, List<Route>> routes;
    private final TorrentController torrentController;
    private final PeerController peerController;
    private final StatsController statsController;
    private final SettingsController settingsController;

    public RestRouter(TorrentController torrentController, PeerController peerController,
            StatsController statsController) {
        this(torrentController, peerController, statsController, null);
    }

    public RestRouter(TorrentController torrentController, PeerController peerController,
            StatsController statsController, SettingsController settingsController) {
        this.settingsController = settingsController;
        this.torrentController = torrentController;
        this.peerController = peerController;
        this.statsController = statsController;
        this.routes = new ConcurrentHashMap<>();
        registerRoutes();
    }

    private void registerRoutes() {
        register("GET", "/api/torrents", (ex, p) -> torrentController.list());
        register("POST", "/api/torrents", (ex, p) -> torrentController.add(readBody(ex, MAX_TORRENT_JSON_BYTES)));
        register("DELETE", "/api/torrents/{hash}", (ex, p) -> torrentController.remove(p.get("hash")));
        register("POST", "/api/torrents/{hash}/start", (ex, p) -> torrentController.start(p.get("hash")));
        register("POST", "/api/torrents/{hash}/stop", (ex, p) -> torrentController.stop(p.get("hash")));
        register("POST", "/api/torrents/{hash}/queue", (ex, p) -> torrentController.move(p.get("hash"), readBody(ex)));
        register("GET", "/api/torrents/{hash}/peers", (ex, p) -> peerController.getPeers(p.get("hash")));
        register("GET", "/api/stats", (ex, p) -> statsController.getStats());
        if (settingsController != null) {
            register("GET", "/api/settings/limits", (ex, p) -> settingsController.getLimits());
            register("PUT", "/api/settings/limits", (ex, p) -> settingsController.putLimits(readBody(ex)));
            register("GET", "/api/settings/queue", (ex, p) -> settingsController.getQueue());
            register("PUT", "/api/settings/queue", (ex, p) -> settingsController.putQueue(readBody(ex)));
        }
    }

    /**
     * Add the routes of the metrics and diagnostics endpoints.
     *
     * @param controller serves them
     */
    public void setObservability(ObservabilityController controller) {
        register("GET", "/api/metrics", (ex, p) -> controller.metrics(ex));
        register("GET", "/api/diagnostics", (ex, p) -> controller.diagnostics(ex));
    }

    /**
     * Add the routes for everything the desktop window can do beyond the basic torrent routes.
     *
     * @param controller serves them
     */
    public void setManagement(ManagementController controller) {
        register("GET", "/api/torrents/{hash}", (ex, p) -> controller.details(p.get("hash")));
        register("POST", "/api/torrents/{hash}/reveal", (ex, p) -> controller.reveal(p.get("hash"), readBody(ex),
                ex.getRemoteAddress() == null ? null : ex.getRemoteAddress().getAddress()));
        register("POST", "/api/torrents/{hash}/files/confirm", (ex, p) -> controller.confirmFiles(p.get("hash"), readBody(ex)));
        register("PUT", "/api/torrents/{hash}/files/{index}",
                (ex, p) -> controller.setFilePriority(p.get("hash"), p.get("index"), readBody(ex)));
        register("POST", "/api/torrents/{hash}/peers/ban", (ex, p) -> controller.banPeer(p.get("hash"), readBody(ex)));
        register("POST", "/api/torrents/{hash}/peers/disconnect",
                (ex, p) -> controller.disconnectPeer(p.get("hash"), readBody(ex)));
        register("POST", "/api/torrents/create", (ex, p) -> controller.createTorrent(readBody(ex)));
        register("GET", "/api/network", (ex, p) -> controller.network(false));
        register("POST", "/api/network/check", (ex, p) -> controller.network(true));
        register("POST", "/api/torrents/pause-all", (ex, p) -> controller.pauseAll());
        register("POST", "/api/torrents/resume-all", (ex, p) -> controller.resumeAll());
        register("GET", "/api/settings", (ex, p) -> controller.getSettings());
        register("PUT", "/api/settings", (ex, p) -> controller.putSettings(readBody(ex)));
        register("POST", "/api/blocklist", (ex, p) -> controller.importBlocklist(readBody(ex)));
    }

    /**
     * Add the player routes.
     *
     * @param controller the player controller
     */
    public void setPlayer(PlayerController controller) {
        register("GET", "/api/player", (ex, p) -> controller.state());
        register("POST", "/api/player/play", (ex, p) -> controller.play(readBody(ex)));
        register("POST", "/api/player/pause", (ex, p) -> controller.pause());
        register("POST", "/api/player/resume", (ex, p) -> controller.resume());
        register("POST", "/api/player/stop", (ex, p) -> controller.stop());
        register("POST", "/api/player/seek", (ex, p) -> controller.seek(readBody(ex)));
        register("POST", "/api/player/speed", (ex, p) -> controller.speed(readBody(ex)));
        register("POST", "/api/player/volume", (ex, p) -> controller.volume(readBody(ex)));
        register("POST", "/api/player/audio", (ex, p) -> controller.audio(readBody(ex)));
        register("POST", "/api/player/subtitle", (ex, p) -> controller.subtitle(readBody(ex)));
    }

    /**
     * Add the "My shares" routes.
     *
     * @param controller the shares controller
     */
    public void setShares(ShareController controller) {
        register("GET", "/api/shares", (ex, p) -> controller.list());
        register("POST", "/api/shares", (ex, p) -> controller.create(readBody(ex)));
        register("GET", "/api/shares/{hash}", (ex, p) -> controller.get(p.get("hash")));
        register("DELETE", "/api/shares/{hash}", (ex, p) -> controller.delete(p.get("hash")));
        register("POST", "/api/shares/{hash}/export", (ex, p) -> controller.export(p.get("hash"), readBody(ex)));
        register("POST", "/api/shares/{hash}/pause", (ex, p) -> controller.pause(p.get("hash")));
        register("POST", "/api/shares/{hash}/resume", (ex, p) -> controller.resume(p.get("hash")));
        register("PUT", "/api/shares/{hash}/terms", (ex, p) -> controller.setTerms(p.get("hash"), readBody(ex)));
    }

    /**
     * Add the watch-party room routes.
     *
     * @param controller the room controller
     */
    public void setRooms(RoomController controller) {
        register("GET", "/api/rooms", (ex, p) -> controller.list());
        register("POST", "/api/rooms", (ex, p) -> controller.create(readBody(ex)));
        register("POST", "/api/rooms/join", (ex, p) -> controller.join(readBody(ex)));
        register("GET", "/api/rooms/hosting", (ex, p) -> controller.hosting());
        register("GET", "/api/rooms/{id}", (ex, p) -> controller.get(p.get("id")));
        register("POST", "/api/rooms/{id}/code", (ex, p) -> controller.makeCode(p.get("id")));
        register("DELETE", "/api/rooms/{id}/code", (ex, p) -> controller.endCode(p.get("id")));
        register("GET", "/api/rooms/{id}/videos", (ex, p) -> controller.videos(p.get("id")));
        register("POST", "/api/rooms/{id}/watch/retry", (ex, p) -> controller.retryWatch(p.get("id")));
        register("DELETE", "/api/rooms/{id}", (ex, p) -> controller.leave(p.get("id")));
        register("POST", "/api/rooms/{id}/say", (ex, p) -> controller.say(p.get("id"), readBody(ex)));
        register("POST", "/api/rooms/{id}/react", (ex, p) -> controller.react(p.get("id"), readBody(ex)));
        register("GET", "/api/rooms/{id}/ice", (ex, p) -> controller.ice(p.get("id")));
        register("POST", "/api/rooms/{id}/moderate", (ex, p) -> controller.moderate(p.get("id"), readBody(ex)));
        register("POST", "/api/rooms/{id}/movie", (ex, p) -> controller.shareMovie(p.get("id"), readBody(ex)));
        register("POST", "/api/rooms/{id}/movie/subtitles", (ex, p) -> controller.shareSubtitles(p.get("id"), readBody(ex)));
        register("GET", "/api/rooms/{id}/movie", (ex, p) -> controller.movie(p.get("id")));
        register("DELETE", "/api/rooms/{id}/movie", (ex, p) -> controller.stopMovie(p.get("id")));
        register("GET", "/api/rooms/{id}/sfu", (ex, p) -> controller.sfu(p.get("id")));
        register("POST", "/api/rooms/{id}/signal", (ex, p) -> controller.signal(p.get("id"), readBody(ex)));
        register("GET", "/api/rooms/{id}/watch", (ex, p) -> controller.watch(p.get("id")));
        register("POST", "/api/rooms/{id}/watch", (ex, p) -> controller.attach(p.get("id"), readBody(ex)));
        register("POST", "/api/rooms/{id}/watch/play", (ex, p) -> controller.command(p.get("id"), "play", null));
        register("POST", "/api/rooms/{id}/watch/pause", (ex, p) -> controller.command(p.get("id"), "pause", null));
        register("POST", "/api/rooms/{id}/watch/seek", (ex, p) -> controller.command(p.get("id"), "seek", readBody(ex)));
        register("POST", "/api/rooms/{id}/watch/speed", (ex, p) -> controller.command(p.get("id"), "speed", readBody(ex)));
        register("POST", "/api/rooms/{id}/watch/react", (ex, p) -> controller.reactAtMoment(p.get("id"), readBody(ex)));
        register("POST", "/api/rooms/{id}/queue", (ex, p) -> controller.queueAdd(p.get("id"), readBody(ex)));
        register("POST", "/api/rooms/{id}/queue/next", (ex, p) -> controller.queueNext(p.get("id")));
        register("POST", "/api/rooms/{id}/queue/{item}/vote",
                (ex, p) -> controller.queueVote(p.get("id"), p.get("item"), readBody(ex)));
        register("DELETE", "/api/rooms/{id}/queue/{item}", (ex, p) -> controller.queueRemove(p.get("id"), p.get("item")));
        register("POST", "/api/rooms/{id}/watch/policy",
                (ex, p) -> controller.command(p.get("id"), "policy", readBody(ex)));
    }

    private record Route(Pattern pattern, List<String> names, String path,
            BiFunction<HttpExchange, Map<String, String>, String> handler) {
    }

    private static final Pattern PATH_PARAMETER = Pattern.compile("[{]([a-z]+)[}]");

    /**
     * Register a route. A path may hold {@code {hash}} (an info hash in hex), {@code {id}} (letters and digits, a room's id) and
     * {@code {index}} (a number).
     */
    private void register(String method, String path,
            BiFunction<HttpExchange, Map<String, String>, String> handler) {
        List<String> names = new ArrayList<>();
        StringBuilder regex = new StringBuilder("^");
        Matcher matcher = PATH_PARAMETER.matcher(path);
        int last = 0;
        while (matcher.find()) {
            regex.append(Pattern.quote(path.substring(last, matcher.start())));
            names.add(matcher.group(1));
            // an index is a number, an id (a room: base32) is letters and digits, a hash is hex
            regex.append(matcher.group(1).equals("index") ? "([0-9]+)"
                    : matcher.group(1).equals("id") ? "([a-zA-Z0-9]+)" : "([a-fA-F0-9]+)");
            last = matcher.end();
        }
        regex.append(Pattern.quote(path.substring(last))).append("$");
        routes.computeIfAbsent(method, k -> new CopyOnWriteArrayList<>())
                .add(new Route(Pattern.compile(regex.toString()), names, path, handler));
    }

    /**
     * Every route this router serves, as {@code METHOD /path}.
     *
     * @return sorted list, parameters written as {@code {hash}} and {@code {index}}
     */
    public List<String> endpoints() {
        List<String> all = new ArrayList<>();
        routes.forEach((method, list) -> list.forEach(route -> all.add(method + " " + route.path())));
        java.util.Collections.sort(all);
        return all;
    }

    public String route(String method, String path, HttpExchange exchange) {
        List<Route> methodRoutes = routes.get(method);
        if (methodRoutes == null) {
            return JsonResponse.error("Method not allowed");
        }
        for (Route route : methodRoutes) {
            Matcher matcher = route.pattern().matcher(path);
            if (matcher.matches()) {
                Map<String, String> params = new HashMap<>();
                for (int i = 0; i < route.names().size(); i++) {
                    params.put(route.names().get(i), matcher.group(i + 1));
                }
                return route.handler().apply(exchange, params);
            }
        }

        return JsonResponse.error("Not found");
    }

    private String readBody(HttpExchange exchange) {
        return readBody(exchange, MAX_JSON_BYTES);
    }

    private String readBody(HttpExchange exchange, int limit) {
        try {
            byte[] body = exchange.getRequestBody().readNBytes(limit + 1);
            if (body.length > limit) {
                throw new HttpStatusException(413, "Request body exceeds " + limit + " bytes");
            }
            return new String(body, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new HttpStatusException(400, "Could not read request body");
        }
    }
}
