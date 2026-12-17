package com.example.jtorrent.relay;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The page a browser gets from a room link ({@code https://<relay>/r/<room>#...}) and the files it loads ({@code /guest/..}).
 * The page is a guest of the room: it speaks the room's protocol itself, so the relay only hands out its files and never
 * learns the room key, which stays in the part of the link after the #. Only text files are served, and only files of the
 * page's own folder (or the jar) by a plain name.
 */
final class GuestSite {

  /** A file of the page. */
  record Page(String type, String body) {
  }

  /**
   * What the page may do: load its own files, talk to this relay and to a call server, show media. No other site's script
   * runs in it, so nothing else can read the key it holds.
   */
  static final String POLICY = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
      + "img-src 'self' data: blob:; media-src 'self' blob: mediastream:; connect-src 'self' ws: wss: https:; "
      + "worker-src 'self' blob:; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

  private static final Pattern ROOM = Pattern.compile("/r/[A-Za-z2-7]{1,40}/?");
  private static final Pattern FILE = Pattern.compile("/guest/([A-Za-z0-9._-]{1,100})");

  private final Path directory;

  GuestSite(Path directory) {
    this.directory = directory;
  }

  /**
   * The page or file an address names.
   *
   * @param path the request path (a query is ignored)
   * @return the page, or null when the address is none of the page's
   */
  Page find(String path) {
    if (path == null) {
      return null;
    }
    int query = path.indexOf('?');
    String clean = query >= 0 ? path.substring(0, query) : path;
    String name;
    if (ROOM.matcher(clean).matches()) {
      name = "guest.html";
    } else {
      var match = FILE.matcher(clean);
      if (!match.matches() || match.group(1).startsWith(".")) {
        return null;
      }
      name = match.group(1);
    }
    String type = typeOf(name);
    if (type == null) {
      return null;
    }
    String body = read(name);
    return body == null ? null : new Page(type, body);
  }

  private static String typeOf(String name) {
    String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
    return switch (extension) {
      case "html" -> "text/html; charset=utf-8";
      case "js", "mjs" -> "text/javascript; charset=utf-8";
      case "css" -> "text/css; charset=utf-8";
      case "svg" -> "image/svg+xml";
      case "json" -> "application/json; charset=utf-8";
      default -> null;
    };
  }

  private String read(String name) {
    try {
      if (directory != null) {
        Path file = directory.resolve(name).normalize();
        return file.startsWith(directory.normalize()) && Files.isRegularFile(file)
            ? Files.readString(file, StandardCharsets.UTF_8) : null;
      }
      try (InputStream in = GuestSite.class.getResourceAsStream("/guest/" + name)) {
        return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
      }
    } catch (IOException e) {
      return null;
    }
  }
}
