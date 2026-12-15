package com.example.jtorrent.watchparty;

/**
 * Where the video is supposed to be, as a line in the host's time: from {@code atHostMillis} on, it is at
 * {@code positionMillis} and moves on at {@code speed} while it plays. Everybody works out the same position for the same
 * instant, whatever their own clocks say.
 *
 * @param seq counts the host's commands; a higher one replaces a lower one
 * @param playing whether the video moves
 * @param positionMillis the position at {@code atHostMillis}
 * @param atHostMillis the instant on the host's clock the line starts at
 * @param speed the speed of playing; 1.0 is normal
 */
public record Timeline(long seq, boolean playing, long positionMillis, long atHostMillis, double speed) {

  /** @return the timeline before the host has said anything: stopped at the start */
  public static Timeline initial() {
    return new Timeline(0, false, 0, 0, 1.0);
  }

  /**
   * Where the video should be.
   *
   * @param hostMillis an instant on the host's clock
   * @return the position in milliseconds, never below zero
   */
  public long positionAt(long hostMillis) {
    if (!playing || hostMillis <= atHostMillis) {
      return Math.max(0, positionMillis);
    }
    return Math.max(0, positionMillis + Math.round((hostMillis - atHostMillis) * speed));
  }
}
