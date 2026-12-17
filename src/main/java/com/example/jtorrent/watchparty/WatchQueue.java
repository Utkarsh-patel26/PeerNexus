package com.example.jtorrent.watchparty;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What the room means to watch next: videos members suggested, each with the members who voted for it. The host keeps the
 * real one and tells everybody its titles and votes; the top vote plays next (the earliest suggestion wins a tie).
 * Not thread safe: the party's one thread uses it.
 */
final class WatchQueue {

  /** How many suggestions wait at most. */
  static final int MAX_ITEMS = 12;

  /**
   * One suggestion.
   *
   * @param id its number in this room
   * @param source what to attach when it plays (kept by the host only)
   * @param addedBy the member who suggested it, as hex
   * @param voters the members who want it, as hex (the one who suggested it counts)
   */
  record Item(long id, PartyMessages.Source source, String addedBy, Set<String> voters) {
  }

  private final Map<Long, Item> items = new LinkedHashMap<>();
  private long nextId = 1;

  /**
   * Suggest a video; the suggester's vote goes with it.
   *
   * @param source the video
   * @param addedBy the suggester's node id
   * @return the new item
   * @throws IllegalStateException when the queue is full or the video is already in it
   */
  Item add(PartyMessages.Source source, byte[] addedBy) {
    if (items.size() >= MAX_ITEMS) {
      throw new IllegalStateException("The queue is full (" + MAX_ITEMS + " videos): let one play or remove one");
    }
    for (Item item : items.values()) {
      if (item.source().locator().equals(source.locator()) && item.source().fileIndex() == source.fileIndex()) {
        throw new IllegalStateException("That video is already in the queue");
      }
    }
    String who = HexFormat.of().formatHex(addedBy);
    Item item = new Item(nextId++, source, who, new LinkedHashSet<>(List.of(who)));
    items.put(item.id(), item);
    return item;
  }

  /**
   * Vote for a video or take the vote back.
   *
   * @param id the item
   * @param voter the member's node id
   * @param on whether the member wants it
   * @return whether anything changed
   */
  boolean vote(long id, byte[] voter, boolean on) {
    Item item = items.get(id);
    if (item == null) {
      return false;
    }
    String who = HexFormat.of().formatHex(voter);
    return on ? item.voters().add(who) : item.voters().remove(who);
  }

  /**
   * Take a video out.
   *
   * @param id the item
   * @return whether it was there
   */
  boolean remove(long id) {
    return items.remove(id) != null;
  }

  /** @return the video with most votes, the earliest suggestion among equals */
  Optional<Item> top() {
    Item best = null;
    for (Item item : items.values()) {
      if (best == null || item.voters().size() > best.voters().size()) {
        best = item;
      }
    }
    return Optional.ofNullable(best);
  }

  /** @return the items in the order they were suggested */
  List<Item> items() {
    return new ArrayList<>(items.values());
  }

  /** @return whether nothing waits */
  boolean isEmpty() {
    return items.isEmpty();
  }

  /** Forget everything (a new host starts with an empty queue). */
  void clear() {
    items.clear();
  }
}
