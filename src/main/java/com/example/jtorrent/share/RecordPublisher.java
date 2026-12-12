package com.example.jtorrent.share;

import com.example.jtorrent.core.PeriodicRunner;
import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.MutableItem;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.identity.NodeIdentity;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Keeps this node's {@link SenderRecord} in the DHT, republished now and then and whenever it changes. */
public final class RecordPublisher implements AutoCloseable {

  /** The salt that separates PeerNexus records from anything else published under the same key. */
  public static final byte[] SALT = "pnx1".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
  /** Nodes keep an item for about two hours; publishing every half hour keeps it alive through losses. */
  public static final long REPUBLISH_MILLIS = 30 * 60 * 1000L;

  private static final Logger logger = Logger.getLogger(RecordPublisher.class);

  private final DhtNode dht;
  private final NodeIdentity identity;
  private final Supplier<SenderRecord> record;
  private final PeriodicRunner runner;
  private final LongSupplier millis;
  private long lastSeq;
  private Runnable cancel;
  private boolean closed;

  /**
   * Create the publisher.
   *
   * @param dht the DHT node to publish through
   * @param identity this node's keys; the NodeId is the record's key
   * @param record what to publish, asked for again at every publication
   * @param runner runs the periodic republication
   * @param millis the wall clock in milliseconds; the sequence numbers follow it
   */
  public RecordPublisher(DhtNode dht, NodeIdentity identity, Supplier<SenderRecord> record, PeriodicRunner runner,
      LongSupplier millis) {
    this.dht = dht;
    this.identity = identity;
    this.record = record;
    this.runner = runner;
    this.millis = millis;
  }

  /** Start republishing periodically. */
  public synchronized void start() {
    if (cancel == null && !closed) {
      cancel = runner.schedule(REPUBLISH_MILLIS, () -> publishNow());
    }
  }

  /**
   * Publish the current record now. The sequence number follows the clock but always moves forward; if nodes still
   * hold a higher one (the clock went back, or another run published later) it goes past that one.
   *
   * @return how many DHT nodes stored it
   */
  public synchronized int publishNow() {
    if (closed) {
      return 0;
    }
    byte[] value = record.get().encode();
    long seq = Math.max(lastSeq + 1, millis.getAsLong() / 1000);
    int stored = dht.putMutable(identity, SALT, value, seq);
    if (stored == 0) {
      java.util.Optional<MutableItem> held = dht.getMutable(identity.nodeId(), SALT);
      if (held.isPresent() && held.get().seq() >= seq) {
        seq = held.get().seq() + 1;
        stored = dht.putMutable(identity, SALT, value, seq);
      }
    }
    lastSeq = Math.max(lastSeq, seq);
    logger.info("Published the sender record to {} DHT nodes (sequence {})", stored, seq);
    return stored;
  }

  /** Something the record says has changed (the relay, the address): publish in the background. */
  public void changed() {
    Thread.ofVirtual().name("record-publish").start(this::publishNow);
  }

  @Override
  public synchronized void close() {
    closed = true;
    if (cancel != null) {
      cancel.run();
      cancel = null;
    }
  }
}
