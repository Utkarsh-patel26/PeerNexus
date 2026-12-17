package com.example.jtorrent.watchparty;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reactions people made at a moment of a video, kept for as long as the room lasts so that anyone who watches the same
 * video later sees them again at the same moment. Each video is told apart by its link and file number. Not thread safe:
 * the party's thread uses it.
 */
final class TimedReactions {

  /** The most reactions kept for one video. */
  static final int MAX_PER_VIDEO = 500;
  /** The most videos kept; the least recently used goes first. */
  static final int MAX_VIDEOS = 20;

  /**
   * One reaction.
   *
   * @param positionMillis where in the video it was made
   * @param emoji what was sent
   * @param from the sender's node id
   */
  record Reaction(long positionMillis, String emoji, byte[] from) {
  }

  private final Map<String, List<Reaction>> byVideo = new LinkedHashMap<>(16, 0.75f, true);

  /**
   * Keep a reaction.
   *
   * @param video the video's key (link and file number)
   * @param reaction the reaction
   */
  void add(String video, Reaction reaction) {
    List<Reaction> list = byVideo.computeIfAbsent(video, k -> new ArrayList<>());
    if (list.size() >= MAX_PER_VIDEO) {
      list.remove(0);
    }
    list.add(reaction);
    while (byVideo.size() > MAX_VIDEOS) {
      byVideo.remove(byVideo.keySet().iterator().next());
    }
  }

  /**
   * What was reacted to a video, in the order of the video.
   *
   * @param video the video's key
   * @return the reactions, earliest moment first
   */
  List<Reaction> of(String video) {
    List<Reaction> list = new ArrayList<>(byVideo.getOrDefault(video, List.of()));
    list.sort((a, b) -> Long.compare(a.positionMillis(), b.positionMillis()));
    return list;
  }

  /** Forget everything (a new host starts with none). */
  void clear() {
    byVideo.clear();
  }
}
