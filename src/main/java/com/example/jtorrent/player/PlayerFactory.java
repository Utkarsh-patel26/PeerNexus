package com.example.jtorrent.player;

import com.example.jtorrent.player.mpv.MpvBackend;
import com.example.jtorrent.player.mpv.MpvLauncher;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/**
 * Chooses and creates the player for a file: mpv when it can be found, otherwise the JavaFX MediaPlayer for the
 * formats it can play, otherwise a clear message that says what to install.
 */
public final class PlayerFactory {

  /** What to do for a file. */
  public enum Kind {
    /** Play with mpv. */
    MPV,
    /** Play with the JavaFX MediaPlayer. */
    FALLBACK,
    /** Nothing can play it. */
    UNAVAILABLE
  }

  /**
   * The choice.
   *
   * @param kind what to use
   * @param message for a person: why the fallback is used, or why nothing can play the file; empty for mpv
   */
  public record Decision(Kind kind, String message) {
  }

  private static final String INSTALL = "Install mpv (https://mpv.io/installation/: apt install mpv, brew install mpv, "
      + "or a Windows build) and PeerNexus finds it, or set PEERNEXUS_MPV to its path.";

  private PlayerFactory() {
  }

  private static volatile FallbackPlayer fallback;

  /**
   * Register the player used when mpv is missing (the window application does; the headless program has none).
   *
   * @param player the fallback, or null for none
   */
  public static void setFallback(FallbackPlayer player) {
    fallback = player;
  }

  /**
   * Decide which player to use.
   *
   * @param mpv the mpv program, if one was found
   * @param javaFxAvailable whether the JavaFX MediaPlayer can be used (a window system is running)
   * @param fileName the file to play
   * @return the choice
   */
  public static Decision decide(Optional<Path> mpv, boolean javaFxAvailable, String fileName) {
    if (mpv.isPresent()) {
      return new Decision(Kind.MPV, "");
    }
    String extension = PlayableFiles.extension(fileName).toUpperCase(Locale.ROOT);
    if (javaFxAvailable && PlayableFiles.builtInPlayerSupports(fileName)) {
      return new Decision(Kind.FALLBACK, "mpv was not found, so the built-in player is used. It plays MP4 (H.264/AAC), "
          + "M4V and audio files (MP3, AAC, WAV, M4A, AIFF) with no subtitle files or audio track choice. " + INSTALL);
    }
    String what = extension.isEmpty() ? "This file" : "A " + extension + " file";
    if (PlayableFiles.builtInPlayerSupports(fileName)) {
      return new Decision(Kind.UNAVAILABLE, what + " needs the built-in player, which only runs in the window "
          + "application, and mpv was not found. " + INSTALL);
    }
    return new Decision(Kind.UNAVAILABLE, what + " cannot be played without mpv, and mpv was not found. The built-in "
        + "player only plays MP4 (H.264/AAC), M4V and audio files (MP3, AAC, WAV, M4A, AIFF). " + INSTALL);
  }

  /**
   * Create the player for a file.
   *
   * @param fileName the file to play
   * @param windowId the native window mpv draws in, or 0 for a window of its own
   * @return the player and the note to show the user (empty for mpv)
   * @throws PlayerException if no player can play the file, or mpv does not start
   */
  public static Created create(String fileName, long windowId) throws PlayerException {
    Optional<Path> mpv = MpvLauncher.find("");
    FallbackPlayer fallbackPlayer = fallback;
    Decision decision = decide(mpv, fallbackPlayer != null && fallbackPlayer.running(), fileName);
    switch (decision.kind()) {
      case MPV -> {
        PlayerBackend backend = MpvLauncher.launch(
            new MpvLauncher.Options(mpv.get(), windowId, "PeerNexus: " + fileName, windowId == 0),
            MpvBackend.Timeouts.normal());
        return new Created(backend, "");
      }
      case FALLBACK -> {
        return new Created(fallbackPlayer.create(), decision.message());
      }
      default -> throw new PlayerException(decision.message());
    }
  }

  /**
   * A created player.
   *
   * @param backend the player
   * @param note a message for the user, or an empty text
   */
  public record Created(PlayerBackend backend, String note) {
  }
}
