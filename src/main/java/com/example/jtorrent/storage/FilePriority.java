package com.example.jtorrent.storage;

/** How much the user wants a file of a torrent. The numbers are what the download state file stores. */
public enum FilePriority {
  SKIP(0), LOW(1), NORMAL(2), HIGH(3);

  private final int level;

  FilePriority(int level) {
    this.level = level;
  }

  public int level() {
    return level;
  }

  /**
   * The priority stored as a number.
   *
   * @param level 0 to 3
   * @return priority
   * @throws IllegalArgumentException for any other number
   */
  public static FilePriority fromLevel(int level) {
    for (FilePriority priority : values()) {
      if (priority.level == level) {
        return priority;
      }
    }
    throw new IllegalArgumentException("Unknown file priority " + level);
  }
}
