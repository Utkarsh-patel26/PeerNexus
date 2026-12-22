package com.example.jtorrent.web;

import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.share.Share;
import com.example.jtorrent.share.ShareJob;
import com.example.jtorrent.share.ShareOptions;
import com.example.jtorrent.share.ShareService;
import com.example.jtorrent.share.ShareTerms;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

/** The shares of this node ("My shares") over REST. Only folders listed in {@code sharedRoots} can be shared. */
public class ShareController {

  private final AppServices services;

  /**
   * Create the controller.
   *
   * @param services the shared services
   */
  public ShareController(AppServices services) {
    this.services = services;
  }

  /**
   * Every share with its status and numbers.
   *
   * @return JSON envelope
   */
  public String list() {
    ShareService shares = services.shares();
    List<Object> all = new ArrayList<>();
    for (Share share : shares.shares()) {
      all.add(shares.info(share.infoHash()).toJson());
    }
    return JsonResponse.success(all);
  }

  /**
   * One share.
   *
   * @param id the share's info hash
   * @return JSON envelope
   */
  public String get(String id) {
    return guarded(() -> JsonResponse.success(services.shares().info(id.toLowerCase(java.util.Locale.ROOT)).toJson()));
  }

  /**
   * Share a file or folder inside one of the allowed roots.
   *
   * @param body {@code {"path": "...", "private": true, "expiresAt": "2030-01-01T00:00:00Z", "maxCopies": 3}}
   * @return JSON envelope with the share and its links
   */
  public String create(String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    Object path = request.get("path");
    if (!(path instanceof String text) || text.isBlank()) {
      throw new HttpStatusException(400, "\"path\" is required");
    }
    if (request.containsKey("private") && !(request.get("private") instanceof Boolean)) {
      throw new HttpStatusException(400, "\"private\" must be true or false");
    }
    Path real = allowed(text);
    ShareTerms terms = terms(request);
    return guarded(() -> {
      ShareService shares = services.shares();
      ShareJob job = shares.createShare(real,
          Boolean.TRUE.equals(request.get("private")) ? ShareOptions.encrypted() : ShareOptions.defaults(), null);
      Share share;
      try {
        share = job.result().get();
      } catch (ExecutionException e) {
        throw new IOException(e.getCause() == null ? e.getMessage() : e.getCause().getMessage(), e);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted while hashing", e);
      }
      if (terms != ShareTerms.NONE) {
        shares.setTerms(share.infoHash(), terms);
      }
      NodeIdentity me = new IdentityStore(Path.of(services.config().getStateDirectory())).loadOrCreate();
      ShareService.Links links = shares.linksFor(share, me, services.linkRelays(), services.linkAddresses());
      Map<String, Object> out = new LinkedHashMap<>(shares.info(share.infoHash()).toJson());
      out.put("link", links.peerNexus());
      out.put("webLink", links.https());
      return JsonResponse.success(out);
    });
  }

  /**
   * Change when a share stops by itself.
   *
   * @param id the share
   * @param body {@code {"expiresAt": "...", "maxCopies": 3}}; nulls and zero clear a limit
   * @return JSON envelope
   */
  public String setTerms(String id, String body) {
    ShareTerms terms = terms(JsonResponse.parse(body));
    return guarded(() -> {
      services.shares().setTerms(id.toLowerCase(java.util.Locale.ROOT), terms);
      return JsonResponse.success(services.shares().info(id.toLowerCase(java.util.Locale.ROOT)).toJson());
    });
  }

  /**
   * Save the share's .torrent next to the files, for other BitTorrent clients (public shares only).
   *
   * @param id the share
   * @param body {@code {"target": "/folder/in/an/allowed/root/name.torrent"}}; the folder must lie inside a shared root
   * @return JSON envelope with the path written
   */
  public String export(String id, String body) {
    Object target = JsonResponse.parse(body).get("target");
    if (!(target instanceof String text) || text.isBlank()) {
      throw new HttpStatusException(400, "\"target\" is required");
    }
    Path file = Path.of(text).toAbsolutePath().normalize();
    Path folder = file.getParent();
    if (folder == null) {
      throw new HttpStatusException(400, "\"target\" needs a folder");
    }
    Path inside = allowed(folder.toString()).resolve(file.getFileName());
    return guarded(() -> {
      services.shares().exportTorrent(id.toLowerCase(java.util.Locale.ROOT), inside);
      return JsonResponse.success(Map.of("path", inside.toString()));
    });
  }

  /**
   * Stop serving a share and keep it.
   *
   * @param id the share
   * @return JSON envelope
   */
  public String pause(String id) {
    return guarded(() -> {
      services.shares().pause(id.toLowerCase(java.util.Locale.ROOT));
      return JsonResponse.success(services.shares().info(id.toLowerCase(java.util.Locale.ROOT)).toJson());
    });
  }

  /**
   * Serve a paused or expired share again.
   *
   * @param id the share
   * @return JSON envelope
   */
  public String resume(String id) {
    return guarded(() -> {
      services.shares().resume(id.toLowerCase(java.util.Locale.ROOT));
      return JsonResponse.success(services.shares().info(id.toLowerCase(java.util.Locale.ROOT)).toJson());
    });
  }

  /**
   * Stop sharing and forget the share; the files stay.
   *
   * @param id the share
   * @return JSON envelope
   */
  public String delete(String id) {
    return guarded(() -> {
      services.shares().unshare(id.toLowerCase(java.util.Locale.ROOT));
      return JsonResponse.success(Map.of("removed", id));
    });
  }

  private interface Action {
    String run() throws IOException;
  }

  private static String guarded(Action action) {
    try {
      return action.run();
    } catch (IllegalArgumentException e) {
      throw new HttpStatusException(404, e.getMessage());
    } catch (IOException e) {
      throw new HttpStatusException(409, e.getMessage());
    }
  }

  /** The real path of a file or folder, which must lie inside one of the configured roots (symbolic links resolved). */
  private Path allowed(String text) {
    List<String> roots = services.config().getSharedRoots();
    if (roots.isEmpty()) {
      throw new HttpStatusException(403, "Sharing through the API is off: list the folders it may share under "
          + "\"sharedRoots\" in config.json");
    }
    Path real;
    try {
      real = Path.of(text).toRealPath();
    } catch (IOException | RuntimeException e) {
      throw new HttpStatusException(404, "This does not exist: " + text);
    }
    for (String root : roots) {
      try {
        Path allowedRoot = Path.of(root).toRealPath();
        if (real.startsWith(allowedRoot) && Files.exists(real)) {
          return real;
        }
      } catch (IOException | RuntimeException e) {
        // a root that does not exist allows nothing
      }
    }
    throw new HttpStatusException(403, "This path is outside the folders the API may share");
  }

  private static ShareTerms terms(Map<String, Object> request) {
    Instant expires = null;
    Object at = request.get("expiresAt");
    if (at != null && !(at instanceof String)) {
      throw new HttpStatusException(400, "\"expiresAt\" must be a UTC timestamp or null");
    }
    if (at instanceof String text) {
      try {
        expires = Instant.parse(text);
      } catch (DateTimeParseException e) {
        throw new HttpStatusException(400, "\"expiresAt\" must be a UTC time like 2030-01-31T12:00:00Z");
      }
    }
    int max = 0;
    Object copies = request.get("maxCopies");
    if (copies != null) {
      if (!(copies instanceof Long number) || number < 0 || number > Integer.MAX_VALUE) {
        throw new HttpStatusException(400, "\"maxCopies\" must be an integer from 0 to 2147483647 or null");
      }
      max = number.intValue();
    }
    return expires == null && max == 0 ? ShareTerms.NONE : new ShareTerms(expires, max);
  }
}
