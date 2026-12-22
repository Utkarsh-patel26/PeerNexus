package com.example.jtorrent.support;

import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.BencodeParser;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-process HTTP tracker on loopback that records every announce it receives.
 */
public final class FakeHttpTracker implements AutoCloseable {

    /** One recorded announce. */
    public record Announce(String event, long uploaded, long downloaded, long left, byte[] peerId,
            int port) {
    }

    private final HttpServer server;
    private final List<Announce> announces = new CopyOnWriteArrayList<>();
    private volatile List<InetSocketAddress> peers = List.of();
    private volatile long intervalSeconds = 1800;
    private volatile Long minIntervalSeconds;
    private volatile java.util.concurrent.CountDownLatch hold;

    public FakeHttpTracker() throws IOException {
        this("127.0.0.1");
    }

    public FakeHttpTracker(String address) throws IOException {
        server = HttpServer.create(new InetSocketAddress(address, 0), 0);
        server.createContext("/announce", exchange -> {
            Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
            announces.add(new Announce(
                    query.getOrDefault("event", ""),
                    Long.parseLong(query.getOrDefault("uploaded", "-1")),
                    Long.parseLong(query.getOrDefault("downloaded", "-1")),
                    Long.parseLong(query.getOrDefault("left", "-1")),
                    query.getOrDefault("peer_id", "").getBytes(StandardCharsets.ISO_8859_1),
                    Integer.parseInt(query.getOrDefault("port", "-1"))));
            java.util.concurrent.CountDownLatch held = hold;
            if (held != null) {
                try {
                    held.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] body = body();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    private byte[] body() throws IOException {
        byte[] compact = new byte[peers.size() * 6];
        int i = 0;
        for (InetSocketAddress peer : peers) {
            System.arraycopy(peer.getAddress().getAddress(), 0, compact, i, 4);
            compact[i + 4] = (byte) (peer.getPort() >> 8);
            compact[i + 5] = (byte) peer.getPort();
            i += 6;
        }
        Map<String, Object> response = new HashMap<>();
        response.put("interval", intervalSeconds);
        if (minIntervalSeconds != null) {
            response.put("min interval", minIntervalSeconds);
        }
        response.put("peers", compact);
        try {
            return BencodeParser.encode(response);
        } catch (BencodeException e) {
            throw new IOException(e);
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String key = pair.substring(0, eq);
            String value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.ISO_8859_1);
            result.put(key, value);
        }
        return result;
    }

    public String announceUrl() {
        return "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort() + "/announce";
    }

    public List<Announce> announces() {
        return announces;
    }

    public List<String> events() {
        return announces.stream().map(Announce::event).toList();
    }

    public FakeHttpTracker returningPeers(InetSocketAddress... peers) {
        this.peers = List.of(peers);
        return this;
    }

    public FakeHttpTracker withInterval(long seconds) {
        this.intervalSeconds = seconds;
        return this;
    }

    /**
     * Record each announce as usual but answer only once the latch is released: a tracker that hangs.
     *
     * @param release opened by the test to let the answers go
     * @return this
     */
    public FakeHttpTracker answeringOnlyAfter(java.util.concurrent.CountDownLatch release) {
        this.hold = release;
        return this;
    }

    public FakeHttpTracker withMinInterval(long seconds) {
        this.minIntervalSeconds = seconds;
        return this;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
