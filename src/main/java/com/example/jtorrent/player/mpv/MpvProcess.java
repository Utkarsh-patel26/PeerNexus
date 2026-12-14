package com.example.jtorrent.player.mpv;

/** The mpv program that runs as a separate process. */
public interface MpvProcess {

  /**
   * Whether it is still running.
   *
   * @return true while it runs
   */
  boolean isAlive();

  /** End it at once. */
  void kill();

  /**
   * The last lines it wrote, for an error message.
   *
   * @return text, possibly empty
   */
  default String lastOutput() {
    return "";
  }
}
