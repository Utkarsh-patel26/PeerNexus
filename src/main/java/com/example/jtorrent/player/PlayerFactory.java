package com.example.jtorrent.player;

import com.example.jtorrent.player.mpv.MpvBackend;
import com.example.jtorrent.player.mpv.MpvLauncher;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/**
 * Creates the player for a file: mpv when it can be found, otherwise a clear message that says what to install.
 */
public final class PlayerFactory {

  /** What to do for a file. */
  public enum Kind {
    /** Play with mpv. */
    MPV,
    /** Nothing can play it. */
    UNAVAILABLE
  }

  /**
   * The choice.
   *
   * @param kind what to use
   * @param message for a person: why nothing can play the file; empty for mpv
   */
  public record Decision(Kind kind, String message) {
  }

  private static final String INSTALL = "Install mpv (https://mpv.io/installation/: apt install mpv, brew install mpv, "
      + "or a Windows build) and PeerNexus finds it, or set PEERNEXUS_MPV to its path.";

  private PlayerFactory() {
  }

  /**
   * Decide which player to use.
   *
   * @param mpv the mpv program, if one was found
   * @param fileName the file to play
   * @return the choice
   */
  public static Decision decide(Optional<Path> mpv, String fileName) {
    if (mpv.isPresent()) {
      return new Decision(Kind.MPV, "");
    }
    String extension = PlayableFiles.extension(fileName).toUpperCase(Locale.ROOT);
    String what = extension.isEmpty() ? "This file" : "A " + extension + " file";
    return new Decision(Kind.UNAVAILABLE, what + " cannot be played because mpv was not found. " + INSTALL);
  }

  /**
   * Create the player for a file.
   *
   * @param fileName the file to play
   * @param windowId the native window mpv draws in, or 0 for a window of its own
   * @return the player and the note to show the user (empty for mpv)
   * @throws PlayerException if mpv is missing or does not start
   */
  public static Created create(String fileName, long windowId) throws PlayerException {
    Optional<Path> mpv = MpvLauncher.find("");
    Decision decision = decide(mpv, fileName);
    if (decision.kind() == Kind.UNAVAILABLE) {
      throw new PlayerException(decision.message());
    }
    PlayerBackend backend = MpvLauncher.launch(
        new MpvLauncher.Options(mpv.get(), windowId, "PeerNexus: " + fileName, windowId == 0),
        MpvBackend.Timeouts.normal());
    return new Created(backend, "");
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
