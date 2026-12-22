package com.example.jtorrent.web;

import com.sun.net.httpserver.HttpServer;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

/** Measures static representation allocations over HTTP loopback on HotSpot. */
public class StaticSiteBench {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("pn-static-bench-");
        Path asset = root.resolve("app.js");
        byte[] content = new byte[768 * 1024];
        new Random(42).nextBytes(content);
        byte[] expected = MessageDigest.getInstance("SHA-256").digest(content);
        Files.write(asset, content);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        var latest = new AtomicLong();
        var handler = new StaticSite(root);
        server.createContext("/", exchange -> {
            long start = bean.getCurrentThreadAllocatedBytes();
            try {
                handler.handle(exchange);
            } finally {
                latest.set(bean.getCurrentThreadAllocatedBytes() - start);
            }
        });
        server.start();
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/app.js");
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            System.out.println("method,allocated_bytes,elapsed_ms,sha256");
            run(client, uri, "GET", expected, latest);
            run(client, uri, "HEAD", null, latest);
        } finally {
            server.stop(0);
            Files.delete(asset);
            Files.delete(root);
        }
    }

    private static void run(HttpClient client, URI uri, String method, byte[] expected, AtomicLong latest)
            throws Exception {
        var request = HttpRequest.newBuilder(uri).method(method, HttpRequest.BodyPublishers.noBody()).build();
        var digest = MessageDigest.getInstance("SHA-256");
        for (int trial = -3; trial < 9; trial++) {
            latest.set(0);
            long start = System.nanoTime();
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            double elapsed = (System.nanoTime() - start) / 1e6;
            long deadline = System.nanoTime() + 1_000_000_000;
            while (latest.get() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            byte[] actual = digest.digest(response.body());
            if (response.statusCode() != 200 || latest.get() == 0
                    || (expected == null ? response.body().length != 0 : !Arrays.equals(actual, expected))) {
                throw new AssertionError("Unexpected response for " + method);
            }
            if (trial >= 0) {
                System.out.printf(Locale.ROOT, "%s,%d,%.3f,%s%n", method, latest.get(), elapsed,
                        HexFormat.of().formatHex(actual));
            }
        }
    }
}
