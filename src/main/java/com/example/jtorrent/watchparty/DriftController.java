package com.example.jtorrent.watchparty;

/**
 * What to do about a player that is not where it should be. A small gap is closed by playing slightly faster or slower,
 * which nobody notices (at most 5%); a big one is closed by seeking.
 */
public final class DriftController {

  /** The gap above which the player seeks, in milliseconds. */
  public static final long HARD_SEEK_MILLIS = 1000;
  /** The gap below which the player is left alone, in milliseconds. */
  public static final long DEADBAND_MILLIS = 25;
  /** The slowest and the fastest the player is made to go, as a share of the normal speed. */
  public static final double MIN_FACTOR = 0.95;
  public static final double MAX_FACTOR = 1.05;
  /** A gap of this many milliseconds asks for the greatest change of speed. */
  private static final double FULL_SCALE_MILLIS = 100.0;

  /** What to do. */
  public sealed interface Action {
    /** Seek to where the video should be. */
    record Seek() implements Action {
    }

    /**
     * Play at this speed.
     *
     * @param speed the speed
     */
    record Speed(double speed) implements Action {
    }
  }

  private DriftController() {
  }

  /**
   * Decide.
   *
   * @param actualMillis where the player is
   * @param expectedMillis where it should be
   * @param baseSpeed the speed the host plays at
   * @return to seek, or the speed to play at (the base speed when the gap is within the dead band)
   */
  public static Action decide(long actualMillis, long expectedMillis, double baseSpeed) {
    long gap = actualMillis - expectedMillis; // positive: ahead
    if (Math.abs(gap) > HARD_SEEK_MILLIS) {
      return new Action.Seek();
    }
    if (Math.abs(gap) <= DEADBAND_MILLIS) {
      return new Action.Speed(baseSpeed);
    }
    double factor = 1.0 - gap / FULL_SCALE_MILLIS * (1.0 - MIN_FACTOR);
    factor = Math.max(MIN_FACTOR, Math.min(MAX_FACTOR, factor));
    return new Action.Speed(baseSpeed * factor);
  }
}
