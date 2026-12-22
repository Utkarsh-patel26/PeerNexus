package com.example.jtorrent.web;

import com.example.jtorrent.player.PlayerException;
import com.example.jtorrent.player.PlayerService;
import java.util.Map;

/** The player over REST: start playing a file of a download, read what it is doing, and drive it. */
public class PlayerController {

  private final PlayerService player;

  /**
   * Create the controller.
   *
   * @param player the player
   */
  public PlayerController(PlayerService player) {
    this.player = player;
  }

  /**
   * What the player is doing.
   *
   * @return JSON envelope with the state, position, buffering and the downloaded ranges
   */
  public String state() {
    return JsonResponse.success(player.snapshot());
  }

  /**
   * Start playing a file of a download. The answer comes at once with the state "loading"; the state tells when it
   * plays or why it could not.
   *
   * @param body {@code {"hash": "...", "file": 0}}
   * @return JSON envelope with the state
   */
  public String play(String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    if (!(request.get("hash") instanceof String hash) || hash.isBlank()) {
      throw new HttpStatusException(400, "\"hash\" is required");
    }
    int file = 0;
    if (request.get("file") != null) {
      if (!(request.get("file") instanceof Number number) || number.intValue() < 0
          || number.doubleValue() != number.intValue()) {
        throw new HttpStatusException(400, "\"file\" must be the number of a file in the download");
      }
      file = number.intValue();
    }
    try {
      player.checkSelection(hash, file);
    } catch (PlayerException e) {
      throw new HttpStatusException(409, e.getMessage());
    }
    int index = file;
    Thread.ofVirtual().name("player-start").start(() -> {
      try {
        player.play(hash, index, 0);
      } catch (PlayerException e) {
        // the service keeps the message; the state shows it
      }
    });
    return JsonResponse.success(Map.of("state", "loading", "hash", hash, "fileIndex", index));
  }

  /**
   * Pause.
   *
   * @return JSON envelope
   */
  public String pause() {
    return act(player::pause);
  }

  /**
   * Go on playing.
   *
   * @return JSON envelope
   */
  public String resume() {
    return act(player::resume);
  }

  /**
   * Stop and close the player.
   *
   * @return JSON envelope
   */
  public String stop() {
    player.stop();
    return state();
  }

  /**
   * Go to a time.
   *
   * @param body {@code {"positionMs": 83456, "play": true}}; with {@code play} it starts playing from there once the
   *     data of that position has arrived
   * @return JSON envelope
   */
  public String seek(String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    if (!(request.get("positionMs") instanceof Number position) || position.longValue() < 0) {
      throw new HttpStatusException(400, "\"positionMs\" is required and cannot be negative");
    }
    boolean play = Boolean.TRUE.equals(request.get("play"));
    return act(() -> player.seek(position.longValue(), play));
  }

  /**
   * Change the speed.
   *
   * @param body {@code {"speed": 1.5}}
   * @return JSON envelope
   */
  public String speed(String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    if (!(request.get("speed") instanceof Number speed)) {
      throw new HttpStatusException(400, "\"speed\" is required");
    }
    return act(() -> player.setSpeed(speed.doubleValue()));
  }

  /**
   * Change the volume, or turn the sound off and on.
   *
   * @param body {@code {"percent": 80}} or {@code {"muted": true}}
   * @return JSON envelope
   */
  public String volume(String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    if (request.get("muted") instanceof Boolean muted) {
      return act(() -> player.setMuted(muted));
    }
    if (!(request.get("percent") instanceof Number percent)) {
      throw new HttpStatusException(400, "\"percent\" or \"muted\" is required");
    }
    return act(() -> player.setVolume(percent.intValue()));
  }

  /**
   * Use an audio track.
   *
   * @param body {@code {"id": 2}}
   * @return JSON envelope
   */
  public String audio(String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    if (!(request.get("id") instanceof Number id)) {
      throw new HttpStatusException(400, "\"id\" is required");
    }
    return act(() -> player.selectAudio(id.intValue()));
  }

  /**
   * Use a subtitle track, or none.
   *
   * @param body {@code {"id": 1}}, or {@code {"id": -1}} for no subtitles
   * @return JSON envelope
   */
  public String subtitle(String body) {
    Map<String, Object> request = JsonResponse.parse(body);
    if (!(request.get("id") instanceof Number id)) {
      throw new HttpStatusException(400, "\"id\" is required");
    }
    return act(() -> player.selectSubtitle(id.intValue()));
  }

  private interface Command {
    void run() throws PlayerException;
  }

  private String act(Command command) {
    try {
      command.run();
    } catch (PlayerException e) {
      throw new HttpStatusException(409, e.getMessage());
    }
    return state();
  }
}
