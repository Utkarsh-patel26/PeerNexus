package com.example.jtorrent.gui.presenter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** What the player window shows, worked out from the player's snapshot: no JavaFX in here, so it can be tested. */
public final class PlayerViewPresenter {

  /** The speeds the speed menu offers. */
  public static final List<Double> SPEEDS = List.of(0.5, 0.75, 1.0, 1.25, 1.5, 2.0, 3.0);

  /** What a key does. */
  public enum KeyAction { TOGGLE_PAUSE, SEEK_BACK, SEEK_FORWARD, SEEK_BACK_LONG, SEEK_FORWARD_LONG, VOLUME_UP,
    VOLUME_DOWN, MUTE, FULLSCREEN, EXIT_FULLSCREEN, FASTER, SLOWER, NONE }

  private PlayerViewPresenter() {
  }

  /**
   * A time as the seek bar shows it.
   *
   * @param millis the time
   * @return {@code m:ss}, or {@code h:mm:ss} from an hour on
   */
  public static String time(long millis) {
    long seconds = Math.max(0, millis) / 1000;
    long hours = seconds / 3600;
    long minutes = seconds / 60 % 60;
    long rest = seconds % 60;
    return hours > 0 ? String.format("%d:%02d:%02d", hours, minutes, rest) : String.format("%d:%02d", minutes, rest);
  }

  /**
   * The key shortcuts: space pauses, left and right seek 5 seconds (30 with Shift), up and down change the
   * volume, F toggles full screen, M mutes, [ and ] change the speed.
   *
   * @param key the JavaFX key name, for example {@code SPACE} or {@code LEFT}
   * @param shift whether Shift is held (a longer jump)
   * @return the action
   */
  public static KeyAction keyAction(String key, boolean shift) {
    return switch (key) {
      case "SPACE", "K" -> KeyAction.TOGGLE_PAUSE;
      case "LEFT" -> shift ? KeyAction.SEEK_BACK_LONG : KeyAction.SEEK_BACK;
      case "RIGHT" -> shift ? KeyAction.SEEK_FORWARD_LONG : KeyAction.SEEK_FORWARD;
      case "UP" -> KeyAction.VOLUME_UP;
      case "DOWN" -> KeyAction.VOLUME_DOWN;
      case "M" -> KeyAction.MUTE;
      case "F", "F11" -> KeyAction.FULLSCREEN;
      case "ESCAPE" -> KeyAction.EXIT_FULLSCREEN;
      case "CLOSE_BRACKET" -> KeyAction.FASTER;
      case "OPEN_BRACKET" -> KeyAction.SLOWER;
      default -> KeyAction.NONE;
    };
  }

  /**
   * How far a key seeks.
   *
   * @param action a seek action
   * @return the change in milliseconds (negative to go back), 0 for other actions
   */
  public static long seekStep(KeyAction action) {
    return switch (action) {
      case SEEK_BACK -> -5_000;
      case SEEK_FORWARD -> 5_000;
      case SEEK_BACK_LONG -> -30_000;
      case SEEK_FORWARD_LONG -> 30_000;
      default -> 0;
    };
  }

  /**
   * The position after a seek step, kept inside the file.
   *
   * @param position now
   * @param step the change
   * @param duration the length, or 0 if unknown
   * @return the new position
   */
  public static long seekTarget(long position, long step, long duration) {
    long target = Math.max(0, position + step);
    return duration > 0 ? Math.min(target, Math.max(0, duration - 1)) : target;
  }

  /**
   * The next speed up or down in the menu's list.
   *
   * @param current the speed now
   * @param faster true for up
   * @return the next speed, or the same one at the end of the list
   */
  public static double nextSpeed(double current, boolean faster) {
    if (faster) {
      for (double speed : SPEEDS) {
        if (speed > current + 1e-9) {
          return speed;
        }
      }
      return SPEEDS.get(SPEEDS.size() - 1);
    }
    for (int i = SPEEDS.size() - 1; i >= 0; i--) {
      if (SPEEDS.get(i) < current - 1e-9) {
        return SPEEDS.get(i);
      }
    }
    return SPEEDS.get(0);
  }

  /**
   * The line under the seek bar that says what the player waits for.
   *
   * @param snapshot the player's snapshot
   * @return the text, empty when all is well
   */
  public static String statusLine(Map<String, Object> snapshot) {
    Object error = snapshot.get("error");
    if (error != null && !error.toString().isBlank()) {
      return error.toString();
    }
    String state = String.valueOf(snapshot.get("state"));
    if (state.equals("loading")) {
      return "Loading... (the first pieces of the file are fetched)";
    }
    if (Boolean.TRUE.equals(snapshot.get("buffering"))) {
      return "Buffering " + snapshot.get("bufferPercent") + "%";
    }
    return "";
  }

  /**
   * The downloaded stretches of the file as pairs of fractions of the seek bar, for drawing.
   *
   * @param snapshot the player's snapshot
   * @return pairs {start, end}, each between 0 and 1
   */
  public static List<double[]> downloadedRanges(Map<String, Object> snapshot) {
    List<double[]> ranges = new ArrayList<>();
    if (snapshot.get("downloaded") instanceof List<?> list) {
      for (Object item : list) {
        if (item instanceof List<?> pair && pair.size() == 2 && pair.get(0) instanceof Number a
            && pair.get(1) instanceof Number b) {
          double start = Math.max(0, Math.min(1, a.doubleValue()));
          double end = Math.max(0, Math.min(1, b.doubleValue()));
          if (end > start) {
            ranges.add(new double[] {start, end});
          }
        }
      }
    }
    return ranges;
  }

  /**
   * The position of the seek bar thumb as a fraction.
   *
   * @param snapshot the player's snapshot
   * @return 0 to 1
   */
  public static double fraction(Map<String, Object> snapshot) {
    long duration = snapshot.get("durationMs") instanceof Number n ? n.longValue() : 0;
    long position = snapshot.get("positionMs") instanceof Number n ? n.longValue() : 0;
    return duration <= 0 ? 0 : Math.max(0, Math.min(1, (double) position / duration));
  }
}
