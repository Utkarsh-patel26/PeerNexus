package com.example.jtorrent.web;

import com.example.jtorrent.watchparty.MovieService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;

/**
 * Plays a shared movie in the browser: {@code GET /movie/<link>} sends the file (with Range requests, so the video
 * element can seek) and {@code GET /movie/<link>/mp4?start=<seconds>} sends what FFmpeg makes of it, for files the
 * browser cannot play as they are. There is no password: the link is the key, it is long and random, belongs to one
 * room and ends when the room stops sharing.
 */
public final class MovieHandler implements HttpHandler {

  private static final int CHUNK = 64 * 1024;

  private final MovieService movies;

  /**
   * Create the handler.
   *
   * @param movies the shared movies
   */
  public MovieHandler(MovieService movies) {
    this.movies = movies;
  }

  @Override
  public void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      String method = exchange.getRequestMethod();
      if (!method.equals("GET") && !method.equals("HEAD")) {
        exchange.getResponseHeaders().set("Allow", "GET, HEAD");
        send(exchange, 405, "text/plain", "only GET and HEAD\n");
        return;
      }
      String rest = exchange.getRequestURI().getPath().substring("/movie/".length());
      String[] parts = rest.split("/", -1);
      Optional<MovieService.Shared> shared = parts.length >= 1 ? movies.byToken(parts[0]) : Optional.empty();
      if (shared.isPresent() && parts.length == 2 && parts[1].equals("subs.vtt")) {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        Optional<String> vtt = movies.subtitles(parts[0]);
        if (vtt.isEmpty()) {
          send(exchange, 404, "text/plain", "no subtitles were chosen\n");
        } else {
          send(exchange, 200, "text/vtt; charset=utf-8", vtt.get());
        }
        return;
      }
      if (shared.isEmpty() || parts.length > 2 || (parts.length == 2 && !parts[1].equals("mp4"))) {
        send(exchange, 404, "text/plain", "no such movie\n");
        return;
      }
      exchange.getResponseHeaders().set("Cache-Control", "no-store");
      if (parts.length == 2) {
        transcoded(exchange, shared.get());
      } else {
        file(exchange, shared.get());
      }
    }
  }

  private void transcoded(HttpExchange exchange, MovieService.Shared shared) throws IOException {
    double start = 0;
    String query = exchange.getRequestURI().getRawQuery();
    if (query != null) {
      for (String pair : query.split("&")) {
        if (pair.startsWith("start=")) {
          try {
            start = Double.parseDouble(pair.substring("start=".length()));
          } catch (NumberFormatException e) {
            start = -1;
          }
          if (start < 0 || Double.isNaN(start) || Double.isInfinite(start)) {
            send(exchange, 400, "text/plain", "start must be a number of seconds, 0 or more\n");
            return;
          }
        }
      }
    }
    if (!movies.canTranscode()) {
      send(exchange, 501, "text/plain", "FFmpeg is not installed, so this video cannot be made playable in the browser. "
          + "Install FFmpeg or choose an MP4 or WebM file.\n");
      return;
    }
    if (exchange.getRequestMethod().equals("HEAD")) {
      exchange.getResponseHeaders().set("Content-Type", "video/mp4");
      exchange.sendResponseHeaders(200, -1);
      return;
    }
    try (InputStream in = movies.transcode(shared, start)) {
      exchange.getResponseHeaders().set("Content-Type", "video/mp4");
      exchange.sendResponseHeaders(200, 0);
      try (OutputStream out = exchange.getResponseBody()) {
        byte[] buffer = new byte[CHUNK];
        int read;
        while ((read = in.read(buffer)) >= 0) {
          out.write(buffer, 0, read);
          out.flush();
        }
      }
    } catch (IOException e) {
      // the viewer closed the page or moved on: closing the stream (above) stops FFmpeg
      exchange.close();
    }
  }

  private void file(HttpExchange exchange, MovieService.Shared shared) throws IOException {
    try (RandomAccessFile file = new RandomAccessFile(shared.file().toFile(), "r")) {
      long length = file.length();
      long from = 0;
      long to = length - 1;
      boolean partial = false;
      String range = exchange.getRequestHeaders().getFirst("Range");
      if (range != null) {
        long[] parsed = parseRange(range, length);
        if (parsed == null) {
          exchange.getResponseHeaders().set("Content-Range", "bytes */" + length);
          send(exchange, 416, "text/plain", "range not satisfiable\n");
          return;
        }
        from = parsed[0];
        to = parsed[1];
        partial = true;
      }
      long count = to - from + 1;
      exchange.getResponseHeaders().set("Content-Type", typeOf(shared.name()));
      exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
      if (partial) {
        exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + length);
      }
      if (exchange.getRequestMethod().equals("HEAD")) {
        exchange.getResponseHeaders().set("Content-Length", String.valueOf(count));
        exchange.sendResponseHeaders(partial ? 206 : 200, -1);
        return;
      }
      exchange.sendResponseHeaders(partial ? 206 : 200, count == 0 ? -1 : count);
      if (count == 0) {
        return;
      }
      file.seek(from);
      try (OutputStream out = exchange.getResponseBody()) {
        byte[] buffer = new byte[CHUNK];
        long left = count;
        while (left > 0) {
          int read = file.read(buffer, 0, (int) Math.min(buffer.length, left));
          if (read < 0) {
            break;
          }
          out.write(buffer, 0, read);
          left -= read;
        }
      } catch (IOException e) {
        exchange.close(); // the viewer went away
      }
    }
  }

  /** {@code bytes=a-b}, {@code bytes=a-} or {@code bytes=-n}; null when it cannot be satisfied. */
  static long[] parseRange(String header, long length) {
    if (!header.startsWith("bytes=") || header.contains(",") || length == 0) {
      return null;
    }
    String spec = header.substring("bytes=".length()).trim();
    int dash = spec.indexOf('-');
    if (dash < 0) {
      return null;
    }
    try {
      String a = spec.substring(0, dash);
      String b = spec.substring(dash + 1);
      long from;
      long to;
      if (a.isEmpty()) {
        long suffix = Long.parseLong(b);
        if (suffix <= 0) {
          return null;
        }
        from = Math.max(0, length - suffix);
        to = length - 1;
      } else {
        from = Long.parseLong(a);
        to = b.isEmpty() ? length - 1 : Math.min(Long.parseLong(b), length - 1);
      }
      return from < 0 || from > to || from >= length ? null : new long[] {from, to};
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static String typeOf(String name) {
    String lower = name.toLowerCase(Locale.ROOT);
    if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) {
      return "video/mp4";
    }
    if (lower.endsWith(".webm")) {
      return "video/webm";
    }
    if (lower.endsWith(".mkv")) {
      return "video/x-matroska";
    }
    if (lower.endsWith(".ogv")) {
      return "video/ogg";
    }
    return "application/octet-stream";
  }

  private static void send(HttpExchange exchange, int status, String type, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", type);
    if (exchange.getRequestMethod().equals("HEAD")) {
      exchange.sendResponseHeaders(status, -1);
      return;
    }
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
