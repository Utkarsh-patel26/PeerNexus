package com.example.jtorrent.config;

import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.relay.RelayEndpoint;
import com.example.jtorrent.util.Json;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Settings that a release build carries inside the application: the relays of whoever publishes the release, so every
 * install can share across the internet without the user editing anything. The release workflow writes
 * {@code release-config.json} into the jar from a repository variable; a source build has no such file and so has no
 * relay at all. A relay named in the user's own {@code config.json} always replaces these.
 */
public final class ReleaseConfig {

  private static final String RESOURCE = "/release-config.json";
  private static final int LIMIT = 64 * 1024;
  private static final Logger logger = Logger.getLogger(ReleaseConfig.class);
  private static volatile List<String> relays;

  private ReleaseConfig() {
  }

  /**
   * The relays of this release.
   *
   * @return relay addresses (empty for a build without a release configuration)
   */
  public static List<String> relays() {
    List<String> cached = relays;
    if (cached == null) {
      try (InputStream in = ReleaseConfig.class.getResourceAsStream(RESOURCE)) {
        cached = in == null ? List.of() : parse(in);
      } catch (IOException | RuntimeException e) {
        logger.warn("The release configuration could not be read: %s", e.getMessage());
        cached = List.of();
      }
      relays = cached;
    }
    return cached;
  }

  /**
   * Read a release configuration.
   *
   * @param in the JSON document, {@code {"relays": ["https://relay.example.org"]}}
   * @return the relays that are usable addresses, in order (an unusable one is left out and logged)
   * @throws IOException if the document cannot be read or is too large
   */
  public static List<String> parse(InputStream in) throws IOException {
    byte[] bytes = in.readNBytes(LIMIT + 1);
    if (bytes.length > LIMIT) {
      throw new IOException("The release configuration is larger than " + LIMIT + " bytes");
    }
    Object parsed = Json.parse(new String(bytes, StandardCharsets.UTF_8));
    List<String> usable = new ArrayList<>();
    if (parsed instanceof Map<?, ?> map && map.get("relays") instanceof List<?> list) {
      for (Object item : list) {
        if (!(item instanceof String text)) {
          continue;
        }
        try {
          RelayEndpoint.parse(text);
          usable.add(text);
        } catch (IllegalArgumentException e) {
          logger.warn("Ignoring the release relay %s: %s", text, e.getMessage());
        }
      }
    }
    return List.copyOf(usable);
  }
}
