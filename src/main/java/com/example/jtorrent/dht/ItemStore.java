package com.example.jtorrent.dht;

import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/** The mutable items one DHT node holds for others: bounded in number and age, and only ever moving forward. */
final class ItemStore {

  /** The result of offering an item; the error code is the KRPC error a node answers with. */
  enum Outcome {
    STORED(0), BAD_SIGNATURE(206), SEQUENCE_TOO_LOW(302), VALUE_TOO_BIG(205), SALT_TOO_BIG(207), BAD_KEY(203);

    final int errorCode;

    Outcome(int errorCode) {
      this.errorCode = errorCode;
    }
  }

  private record Held(MutableItem item, long storedAt) {
  }

  private final LongSupplier clock;
  private final int capacity;
  private final long timeToLiveMillis;
  private final Map<String, Held> items = new LinkedHashMap<>();

  ItemStore(LongSupplier clock, int capacity, long timeToLiveMillis) {
    this.clock = clock;
    this.capacity = capacity;
    this.timeToLiveMillis = timeToLiveMillis;
  }

  synchronized Outcome put(MutableItem item) {
    if (item.key().length != 32 || item.signature().length != 64) {
      return Outcome.BAD_KEY;
    }
    if (item.salt().length > MutableItem.MAX_SALT) {
      return Outcome.SALT_TOO_BIG;
    }
    if (item.value().length > MutableItem.MAX_VALUE) {
      return Outcome.VALUE_TOO_BIG;
    }
    if (!item.verify()) {
      return Outcome.BAD_SIGNATURE;
    }
    long now = clock.getAsLong();
    dropExpired(now);
    String target = HexFormat.of().formatHex(item.target());
    Held existing = items.get(target);
    if (existing != null) {
      long heldSeq = existing.item().seq();
      boolean sameValue = java.util.Arrays.equals(existing.item().value(), item.value());
      if (item.seq() < heldSeq || item.seq() == heldSeq && !sameValue) {
        return Outcome.SEQUENCE_TOO_LOW;
      }
      items.remove(target);
    } else if (items.size() >= capacity) {
      String oldest = null;
      long oldestAt = Long.MAX_VALUE;
      for (Map.Entry<String, Held> entry : items.entrySet()) {
        if (entry.getValue().storedAt() < oldestAt) {
          oldestAt = entry.getValue().storedAt();
          oldest = entry.getKey();
        }
      }
      items.remove(oldest);
    }
    items.put(target, new Held(item, now));
    return Outcome.STORED;
  }

  synchronized Optional<MutableItem> get(byte[] target) {
    dropExpired(clock.getAsLong());
    Held held = items.get(HexFormat.of().formatHex(target));
    return held == null ? Optional.empty() : Optional.of(held.item());
  }

  synchronized int size() {
    dropExpired(clock.getAsLong());
    return items.size();
  }

  private void dropExpired(long now) {
    items.values().removeIf(held -> now - held.storedAt() > timeToLiveMillis);
  }
}
